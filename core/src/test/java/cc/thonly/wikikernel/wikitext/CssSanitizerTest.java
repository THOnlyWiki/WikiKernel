package cc.thonly.wikikernel.wikitext;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CssSanitizerTest {

    @Test
    void rejectsObfuscatedExecutablesAndUnsafeUrls() {
        assertEquals("", CssSanitizer.sanitize("@im/*x*/port 'https://evil.test/a';"));
        assertEquals("", CssSanitizer.sanitize("a{width:expre\\73sion(alert(1))}"));
        assertEquals("", CssSanitizer.sanitize("a{background:url(javascript:alert(1))}"));
    }

    @Test
    void escapesLessThanSoStyleTagCannotBeClosed() {
        assertEquals("\\3C /style>\nbody {}", CssSanitizer.sanitize("</style>\nbody {}"));
        assertEquals(".x > .y {}", CssSanitizer.sanitize(".x > .y {}"));
        assertEquals("", CssSanitizer.sanitize(null));
        assertEquals("", CssSanitizer.sanitize(""));
    }
}
