# Re-basing ixcache on JRoot

What has to change, what has already been changed on the `rebase-on-jroot`
branch, and what JRoot still cannot do for ixcache. Written after doing the
work, not before it: every claim below was compiled or run.

The short answer is that the **origin client is a contained rebase and it
works** — the branch in this repository runs ixcache's front end and cache
engine with JRoot fetching the bytes, proved end to end against CERN. The
**cache engine is not** a rebase ixcache should take yet; the reasons are in
§4 with a gap list, because JRoot now has a block cache of its own and the two
are not the same object.

## 1. What is on this branch

| change | where |
| --- | --- |
| JRoot is a dependency | `pom.xml` (`io.github.rob-c:jroot:0.1.0-SNAPSHOT`, local until released) |
| the origin client, on JRoot | `origin/jroot/JrootBackend.java`, `origin/jroot/JrootOriginConfig.java` |
| a switch, so both clients can be run | `Server.java` (`IXCACHE_ORIGIN_CLIENT=jroot|native`, default `native`) |

`JrootBackend` implements the same two interfaces the native client does —
`server.Backend` (`open`, `stat`) and `server.OpenFile` (`readv`, `close`,
`bytesFromOrigin`) — so **nothing above the seam changed**: `CachingBackend`,
`Cache`, `MultiCache`, `ClientHandler` and `XrootdServer` are byte-for-byte the
ones on `main`. That is the whole claim of the rebase, and it holds because
the seam was drawn with no protocol in it.

### It runs

```
IXCACHE_ORIGIN_CLIENT=jroot IXCACHE_PORT=1092 IXCACHE_AUTH=none \
IXCACHE_CACHE_DIR=/tmp/ixcache-fork-cache \
java -cp "target/ixcache-0.1.0-SNAPSHOT.jar:target/lib/*" org.atlasml.ixcache.Server
```

with JRoot's own client in front of it, reading a 5.9 GB EOS file through the
cache:

```
through ixcache  size 5890009545 bytes
first read       1048576 bytes in 280 ms (fetched through JRoot)
second read      1048576 bytes in 2 ms (from the cache)
same bytes       true
```

The stack that answered that is: JRoot client → xrootd4j front end → ixcache
`Cache` → `JrootBackend` → JRoot origin client → `eospublic.cern.ch`. The
cache directory holds 1.0 MiB afterwards, in ixcache's own `cc/` layout, and
`./mvnw test` is 68/68 green — the rebase is invisible from above.

## 2. What the adapter had to reconcile

Three things, all found by compiling rather than by reading:

1. **Failure types.** ixcache's futures carry `NoSuchFileException`,
   `XrootdException` (checked) and `IOException`; JRoot throws unchecked
   `XrdServerException`, `XrdConnectionException`, `XrdAuthException`,
   `XrdProtocolException`. The two libraries use the *same* `kXR_*` numbering,
   so the mapping is exact rather than approximate:
   `isNotFound()` → `NoSuchFileException`, any other server refusal →
   `XrootdException(server.code(), …)`, a link failure → `IOException`. The
   origin's real error code therefore still reaches the client, which the
   native client did by constructing `XrootdException` itself.
2. **Blocking versus futures.** ixcache's engine is `CompletableFuture`-based
   on Netty's event loop. JRoot's calls block the calling thread by design
   (one reader thread per connection multiplexes the socket). The adapter runs
   each origin call on a **virtual thread** and completes the future from
   there. The number of them is bounded by the cache's fetch budget, not by
   the number of clients, so this is a few hundred objects per thousand
   clients — but it is a real change in shape, and it is the one thing to
   watch under the 1,000-client load test.
3. **The opaque data.** ixcache forwards the client's CGI to the origin and a
   redirected origin appends its own (`?cap.key=…`, as EOS does). JRoot keeps
   the URL's CGI across redirects, and `RequestPath` supplies it, so the
   capability token arrives intact — but the adapter re-assembles the origin
   URL by hand (`JrootBackend.target`) and this is the first thing to test
   against a site that requires those tokens.

Two capabilities arrive that the native client did not have, both behind
environment flags so a like-for-like measurement is still possible:

- `IXCACHE_ORIGIN_REPLICAS=on` asks the managers where else the file lives
  (`deepLocate`) and hands JRoot a replica list, so a data server that will not
  answer is replaced for the block being fetched.
- a bearer token (`BEARER_TOKEN` / `IXCACHE_ORIGIN_TOKEN`) and TLS
  (`roots://` in the path) — the native client had neither.

## 3. What is left to finish phase A

- [ ] `JrootBackendTest`: a small `ServerSocket` mock in this repository's test
      tree, the way `OriginBackendTest` has one, covering open/stat/readv,
      a redirect, a wait, and each failure mapping in §2.1. Nothing above the
      seam needs a test; this adapter does.
- [ ] The Docker suite (`xrdcp`, ROOT, origin-stopped, restart) run twice, once
      per `IXCACHE_ORIGIN_CLIENT`, with the same files compared byte for byte.
- [ ] `ixbench` cold/hot numbers per client, from the same client host, so the
      "no more than 20% slower on the first read" criterion is measured rather
      than assumed.
- [ ] `IXCACHE_ORIGIN_POOL`/`IXCACHE_ORIGIN_IDLE` documented in `README.md`
      next to the other `IXCACHE_*` settings, and in `docs/`.
- [ ] A released JRoot (not a local `0.1.0-SNAPSHOT`) before this can merge;
      the pin belongs in `dependencyManagement` with the reason, as `canl`
      and BouncyCastle already are.
- [ ] Delete `origin/` (1,546 lines over ten files) once parity holds. Not
      before: it is the reference the parity run compares against.

## 4. The cache engine is a different question

JRoot now carries `cache/BlockMap`, `cache/CachedFile`, `cache/BlockCache` and
`cache/Origin` — a block cache of its own. It overlaps ixcache's `cache/`
package (1,431 lines over ten files) but it is not a superset, and the
differences are all in the direction of things a *server* needs and a library
does not:

| ixcache has | JRoot has | consequence |
| --- | --- | --- |
| block size frozen **per file** in `FileMeta` | block size **per cache**, and a mismatch discards the entry | changing `IXCACHE_BLOCK_SIZE` on a running cache is a phase-4 experiment in ixcache; on JRoot's cache it would be a flush |
| `WriteBudget`: bounds bytes waiting to be written to one disk, and stops caching (but still serves) when the disk falls behind | nothing — a fetch writes before it returns | a slow NVMe under a fast WAN would back up inside JRoot's fetch path instead of degrading |
| `MultiCache`: several disks, placement weighted by free space below the high watermark, per-disk LRU | one directory, one LRU | ixcache's multi-NVMe deployment is a first-class feature (`IXCACHE_CACHE_DIR` takes a list) |
| `ReadResult`: bytes hit, bytes fetched, bytes out per read, feeding telemetry | `Stats` counters per entry | telemetry schema v1 would have to be re-derived |
| Rucio `scope:name` cache keys with the md5 layout check | a caller-supplied key | the key derivation stays in ixcache either way — this one is a wash |
| single-flight per **block** | single-flight per **run** | JRoot's is coarser and slightly better for the WAN, slightly worse for two readers wanting neighbouring blocks |

So the recommendation is:

1. **Phase A (this branch): origin only.** Ship it. It deletes the protocol
   code, the patched `GSIRequestHandler` dependency on the origin side and the
   xrootd4j GSI client plumbing, and it buys TLS, tokens and replica failover.
2. **Phase B, later and separately:** move the engine to JRoot's `BlockCache`
   only if (a) multi-disk is dropped or pushed into JRoot as a `MultiCache`
   equivalent, (b) a write budget exists there, and (c) `ReadResult`-shaped
   accounting is available for telemetry. Until then ixcache's `Cache` stays
   and JRoot supplies only the bytes — which is exactly what this branch does.

The one thing that should *not* happen is both caches at once in one process.
`CachingBackend` in front of a JRoot `BlockCache` in front of the origin would
double the fetch path and halve the hit accounting.

## 5. Dependencies, versions, packaging

- `jroot` has no runtime dependencies, so `target/lib` grows by one 367 KB jar
  and no transitive surface. `dependency:copy-dependencies` picks it up, and
  the `Dockerfile`'s classpath ordering (ixcache's jar first, for the patched
  `GSIRequestHandler`) is unaffected: JRoot's packages are `io.github.robc.*`.
- The `canl` 2.9.0 / BouncyCastle ≤ 1.85 pin stays — it is the **front end's**
  client-facing GSI. The rebase stops the origin side from being a second
  consumer of it, which is a risk reduction, not a removal.
- Licence: ixcache is MIT and JRoot is LGPL-3.0. Linking an LGPL library from
  MIT code is fine; if the maintainers would rather not, the alternative is to
  relicense JRoot or keep the native client — a decision for the project, and
  worth recording in `README.md` when this merges.

## 6. Cutover

1. Both clients in one image, chosen by `IXCACHE_ORIGIN_CLIENT`.
2. Run the parity matrix from §3 in CI, nightly, with the same origin.
3. Flip one cache instance, watch `/readyz`, telemetry schema v1 fields and
   `ixbench` cold/hot for a week.
4. Flip the rest; keep the flag for a release; then delete `origin/`.
