package cn.edu.nju.legalargument.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TextIntervalTest {

  @Test
  void halfOpenIntervalDoesNotOverlapAtTouchingEndpoint() {
    TextInterval a = new TextInterval(0, 5);
    TextInterval b = new TextInterval(5, 9);
    assertEquals(5, a.length16());
    assertFalse(a.overlaps(b));
    assertFalse(b.overlaps(a));
  }

  @Test
  void overlappingAndEmptyIntervals() {
    assertTrue(new TextInterval(0, 5).overlaps(new TextInterval(4, 8)));
    TextInterval empty = new TextInterval(3, 3);
    assertEquals(0, empty.length16());
    assertFalse(empty.overlaps(new TextInterval(0, 5)));
  }

  @Test
  void rejectsInvalidBounds() {
    assertThrows(IllegalArgumentException.class, () -> new TextInterval(-1, 2));
    assertThrows(IllegalArgumentException.class, () -> new TextInterval(5, 4));
  }
}
