package cn.edu.nju.legalargument.proposition;

import java.util.List;
import java.util.Set;

/** Stable element identity, text coordinates and provenance of an annotation. */
public record PropositionElement(
    String elementId, int displayNo, int start16, int end16, String typeCode, String quoteHash,
    Set<String> flags, List<String> sourceSubmissionIds) {
  public PropositionElement {
    flags = Set.copyOf(flags);
    sourceSubmissionIds = List.copyOf(sourceSubmissionIds);
  }

  public PropositionElement withDisplayNo(int number) {
    return new PropositionElement(elementId, number, start16, end16, typeCode, quoteHash,
        flags, sourceSubmissionIds);
  }
}
