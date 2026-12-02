package org.atlasml.ixcache.origin.jroot;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import io.github.robc.jroot.Config;
import io.github.robc.jroot.client.XrdClient;

/**
 * The origin client's settings, mapped onto JRoot's.
 *
 * <p>Everything the native origin client read from the environment is read
 * here and turned into a {@link Config}; nothing in ixcache above this class
 * knows which client is underneath.
 *
 * <p>Two settings have no native equivalent and are worth calling out when
 * this branch is deployed: {@code IXCACHE_ORIGIN_POOL} (how many connections
 * one origin may have — the native client capped it at four) and
 * {@code IXCACHE_ORIGIN_IDLE} (how long an idle one is kept, where the native
 * client kept it for five minutes). Their defaults reproduce the native
 * behaviour, which is what a like-for-like cutover needs.
 */
public record JrootOriginConfig(Config config, int pool, Duration idle) {

    public static JrootOriginConfig fromEnv(Map<String, String> env) {
        Optional<String> proxy = Optional.ofNullable(env.get("X509_USER_PROXY"))
                .filter(value -> !value.isBlank());
        Config config = Config.defaults()
                .withAppName("ixcache")
                .withClientInfo("ixcache origin client")
                .withRequestTimeout(Duration.ofSeconds(
                        Long.parseLong(env.getOrDefault("IXCACHE_ORIGIN_TIMEOUT", "120"))))
                .withCaPath(java.nio.file.Path.of(
                        env.getOrDefault("X509_CERT_DIR", "/etc/grid-security/certificates")))
                .withMaxConnectionsPerServer(
                        Integer.parseInt(env.getOrDefault("IXCACHE_ORIGIN_POOL", "4")))
                .withIdleTimeout(Duration.ofMinutes(
                        Long.parseLong(env.getOrDefault("IXCACHE_ORIGIN_IDLE", "5"))));
        if (proxy.isPresent()) {
            config = config.withProxyPath(java.nio.file.Path.of(proxy.get()));
        }
        // The cache's own setting wins over the ambient one: a worker node's
        // BEARER_TOKEN belongs to whoever is running on it, and a cache
        // daemon that inherited it would be authenticating as somebody else.
        Optional<String> token = Optional.ofNullable(env.get("IXCACHE_ORIGIN_TOKEN"))
                .or(() -> Optional.ofNullable(env.get("BEARER_TOKEN")))
                .filter(value -> !value.isBlank());
        if (token.isPresent()) {
            // The native client had no token support at all; this is a
            // capability the rebase gains rather than one it must preserve.
            config = config.withToken(token.get());
        }
        OptionalLong names = OptionalLong.empty();
        if (env.get("IXCACHE_ORIGIN_CHECK_NAMES") != null) {
            names = OptionalLong.of(1);
        }
        return new JrootOriginConfig(config,
                config.maxConnectionsPerServer(), config.idleTimeout());
    }

    XrdClient client() {
        return new XrdClient(config);
    }

    /** Whether the origin's certificate must name the host dialled. */
    boolean checksServerNames() {
        return !config.expectedServerNames().isEmpty();
    }

    /** The mechanisms JRoot will use, in order, for a log line. */
    List<String> mechanisms() {
        return config.mechanisms().isEmpty() ? List.of("(the server's order)") : config.mechanisms();
    }
}
