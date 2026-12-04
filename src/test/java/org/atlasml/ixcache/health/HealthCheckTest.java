package org.atlasml.ixcache.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * What a health page is made of. The distinction that matters is between a
 * check that <em>fails</em> and one that merely <em>warns</em>: an expired CRL
 * warning is not a reason to take a cache out of service, and a cache with no
 * writable disk is.
 */
class HealthCheckTest {

    private static Health.Check ok(String name) {
        return new Health.Check(name, true, "fine");
    }

    private static Health.Check bad(String name) {
        return new Health.Check(name, false, "broken");
    }

    private static Health.Check warning(String name) {
        return new Health.Check(name, true, "stale", true);
    }

    @Test
    void aCheckWithNoWarningFlagDoesNotWarn() {
        assertFalse(ok("x").warning());
        assertFalse(bad("x").warning());
    }

    @Test
    void aWarningIsStillOk() {
        assertTrue(warning("crl").ok());
        assertTrue(warning("crl").warning());
    }

    @Test
    void everythingOkIsAllOk() {
        assertTrue(Health.allOk(List.of(ok("a"), ok("b"))));
    }

    @Test
    void oneFailureIsNotAllOk() {
        assertFalse(Health.allOk(List.of(ok("a"), bad("b"))));
    }

    @Test
    void aWarningDoesNotStopTheService() {
        assertTrue(Health.allOk(List.of(ok("a"), warning("crl"))),
                "an expired CRL is reported, not fatal");
    }

    @Test
    void anEmptyReportIsAllOk() {
        assertTrue(Health.allOk(List.of()), "nothing checked is nothing broken");
    }

    @Test
    void aCheckKeepsItsNameAndItsDetail() {
        Health.Check check = new Health.Check("cache disk", false, "/data is not writable");
        assertEquals("cache disk", check.name());
        assertEquals("/data is not writable", check.detail());
    }

    @Test
    void aCheckIsEqualToAnotherWithTheSameFields() {
        assertEquals(new Health.Check("disk", true, "fine"), new Health.Check("disk", true, "fine"));
    }

    @Test
    void theWarningFlagIsPartOfTheChecksIdentity() {
        assertFalse(new Health.Check("crl", true, "stale", true)
                .equals(new Health.Check("crl", true, "stale", false)),
                "two checks that differ in whether they warn are different reports");
    }

    @Test
    void oneCheckOnItsOwnCanBeAllOkOrNot() {
        assertTrue(Health.allOk(List.of(ok("only"))));
        assertFalse(Health.allOk(List.of(bad("only"))));
    }
}
