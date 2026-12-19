package cn.edu.nju.legalargument.proposition;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RelationComparisonDeterminismTest {
  @TestFactory
  Stream<DynamicTest> pairingExamples() throws Exception {
    List<DynamicTest> tests = new ArrayList<>();
    for (JsonNode example : read("contracts/proposition/difference-rules.json")
        .path("relationDiff").path("pairing").path("examples")) {
      tests.add(DynamicTest.dynamicTest(example.path("name").asText(), () -> {
        List<RelationComparison.ParsedRelation> left = relations(example.path("left"));
        List<RelationComparison.ParsedRelation> right = relations(example.path("right"));
        List<Expected> expected = new ArrayList<>();
        for (JsonNode item : example.path("expected")) {
          expected.add(new Expected(item.path("code").asText(),
              item.path("left").asText(null), item.path("right").asText(null)));
        }
        for (List<RelationComparison.ParsedRelation> a : permutationsOfTwo(left)) {
          for (List<RelationComparison.ParsedRelation> b : permutationsOfTwo(right)) {
            var actual = new RelationComparison().compare(a, b).stream()
                .map(d -> new Expected(d.code(), id(d.left()), id(d.right()))).toList();
            assertEquals(expected, actual, "交换任一输入顺序不得改变差异定位");
          }
        }
      }));
    }
    assertEquals(3, tests.size());
    return tests.stream();
  }

  private record Expected(String code, String left, String right) {}

  private static List<RelationComparison.ParsedRelation> relations(JsonNode values) {
    List<RelationComparison.ParsedRelation> result = new ArrayList<>();
    for (JsonNode value : values) {
      List<String> operands = new ArrayList<>();
      value.path("operands").forEach(item -> operands.add(item.asText()));
      String id = value.path("id").asText();
      result.add(new RelationComparison.ParsedRelation(id, id,
          new RelationComparison.Signature(value.path("type").asText(), operands), null));
    }
    return result;
  }

  private static List<List<RelationComparison.ParsedRelation>> permutationsOfTwo(
      List<RelationComparison.ParsedRelation> values) {
    List<RelationComparison.ParsedRelation> reverse = new ArrayList<>(values);
    Collections.reverse(reverse);
    return List.of(values, reverse);
  }

  private static String id(RelationComparison.ParsedRelation relation) {
    return relation == null ? null : relation.relationId();
  }
}

