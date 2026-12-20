package com.dee;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TemplateNamesTest {
    @Test
    void plainNameIsKept() {
        assertEquals("tree", TemplateNames.sanitize("tree"));
        assertEquals("my tree", TemplateNames.sanitize("  my tree  "));
    }

    @Test
    void emptyOrUnusableBecomesNull() {
        assertNull(TemplateNames.sanitize(null));
        assertNull(TemplateNames.sanitize("   "));
        assertNull(TemplateNames.sanitize("///"));
        assertNull(TemplateNames.sanitize("..."));
    }

    @Test
    void forbiddenCharactersBecomeUnderscores() {
        assertEquals("a_b_c", TemplateNames.sanitize("a:b*c"));
    }

    @Test
    void leadingDotsAreRemoved() {
        assertEquals("hidden", TemplateNames.sanitize("..hidden"));
    }

    @Test
    void oneFolderLevelIsAllowed() {
        assertEquals("trees/oak", TemplateNames.sanitize("trees/oak"));
        assertEquals("trees/oak", TemplateNames.sanitize("trees\\oak"));
    }

    @Test
    void deeperPathsAreFlattenedIntoTheName() {
        assertEquals("a/b_c_d", TemplateNames.sanitize("a/b/c/d"));
    }

    @Test
    void parentDirectoryEscapeIsImpossible() {
        assertEquals("evil", TemplateNames.sanitize("../evil"));
        assertEquals("a/evil", TemplateNames.sanitize("a/../evil"));
    }

    @Test
    void partsAreLimitedInLength() {
        String longName = "x".repeat(200);
        assertEquals(TemplateNames.MAX_PART, TemplateNames.sanitize(longName).length());
    }
}
