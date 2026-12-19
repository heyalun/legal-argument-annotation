package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.MAPPER;
import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.read;

/**
 * Test-only bridge from contract fixtures to real proposition application services.
 * No expected response is supplied to a service. The platform's HTTP error catalog is read
 * at the boundary; the proposition domain itself is independent of Spring/HTTP/SQL.
 */
public final class PropositionDomainTestDriver implements PropositionContractDriver {
  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-19T00:00:00Z"), ZoneOffset.UTC);

  @Override
  public Session prepare(Scenario scenario) {
    JsonNode initial = scenario.initialState();
    var actor = new PropositionWorkspace.Actor(initial.path("actorId").asText(),
        Set.copyOf(strings(initial.path("actorRoles"))));
    var document = new PropositionWorkspace.Document(
        initial.path("workId").asText(), "t_2026_001",
        initial.path("dRev").asText(), initial.path("gRev").asText(), initial.path("cRev").asText(),
        initial.path("dText").asText(), intervals(initial.path("cutUnits")),
        Set.copyOf(strings(initial.path("enabledLabelCodes"))));
    List<PropositionElement> draft = elements(initial.path("elements"));
    var prerequisites = new PropositionWorkspace.Prerequisites(
        initial.path("submitted").asInt(), initial.path("required").asInt(),
        initial.path("requiredRelation").asInt(), initial.path("relationAdjudicatorId").asText(),
        initial.path("submissionDigest").asText(), strings(initial.path("participantIds")),
        strings(initial.path("sourceSubmissionIds")),
        initial.path("coAssigned").asBoolean() && initial.path("noAlternateAdjudicator").asBoolean()
            ? Set.of(actor.id()) : Set.of(),
        false, true, 0, Set.of(), true);
    List<PropositionWorkspace.FreezeReceipt> receipts = new ArrayList<>();
    List<PropositionWorkspace.FrozenVersion> history = new ArrayList<>();
    String activePRev = initial.path("activePRev").isNull() ? null : initial.path("activePRev").asText(null);
    if (activePRev != null) {
      Map<String, Integer> labels = new LinkedHashMap<>();
      draft.forEach(e -> labels.merge(e.typeCode(), 1, Integer::sum));
      history.add(new PropositionWorkspace.FrozenVersion(activePRev, document.workId(),
          document.taskId(), document.dRev(), document.gRev(), document.cRev(), 1, "ACTIVE",
          CLOCK.instant().toString(), initial.path("actorId").asText(),
          prerequisites.participantIds(), prerequisites.sourceSubmissionIds(),
          "dec_previous", initial.path("reason").asText(), strings(initial.path("guideClauses")),
          draft, labels, 0, "1.0"));
    }
    if (scenario.priorResponse() != null) {
      JsonNode old = scenario.priorResponse().body();
      var previous = new PropositionWorkspace.FreezeResult(
          old.path("workId").asText(), old.path("pRev").asText(),
          old.path("state").asText(), old.path("revision").asLong());
      receipts.add(new PropositionWorkspace.FreezeReceipt(actor.id(),
          scenario.request().headers().get("Idempotency-Key"),
          freezePayload(scenario.request().body()), previous));
    }
    var workspace = new PropositionWorkspace(document, initial.path("state").asText(), activePRev,
        initial.path("revision").asLong(), draft, prerequisites,
        new PropositionWorkspace.DecisionDraft("dec_saved", initial.path("reason").asText(),
            strings(initial.path("guideClauses"))), history, receipts, CLOCK);
    var settings = new ConsistencySettings(weights(initial.path("weights")));
    return new DomainSession(workspace, settings, actor, initial, loadErrorStatuses());
  }

  @Override
  public JsonNode calculateConsistency(JsonNode input) {
    var calculator = new ConsistencyCalculator();
    return MAPPER.valueToTree(calculator.calculate(
        new ConsistencyCalculator.Counts(input.path("elementComparable").asInt(),
            input.path("elementConsistent").asInt()),
        new ConsistencyCalculator.Counts(input.path("relationComparable").asInt(),
            input.path("relationConsistent").asInt()),
        weights(input.path("weights"))));
  }

  private static final class DomainSession implements Session {
    private final PropositionWorkspace workspace;
    private final ConsistencySettings settings;
    private final PropositionWorkspace.Actor actor;
    private final JsonNode initial;
    private final Map<String, Integer> statuses;

    private DomainSession(PropositionWorkspace workspace, ConsistencySettings settings,
        PropositionWorkspace.Actor actor, JsonNode initial, Map<String, Integer> statuses) {
      this.workspace = workspace;
      this.settings = settings;
      this.actor = actor;
      this.initial = initial;
      this.statuses = statuses;
    }

    @Override
    public Response execute(Request request) {
      try {
        JsonNode body = request.body();
        String path = request.path();
        if ("POST".equals(request.method()) && path.endsWith("/freeze")) {
          var command = new PropositionWorkspace.FreezeCommand(
              request.headers().get("Idempotency-Key"), revision(request), freezePayload(body));
          return ok(workspace.freeze(actor, command));
        }
        if ("PUT".equals(request.method()) && path.contains("/pRevs/")) {
          // The frozen snapshot must reject attempts to edit even by the adjudicator.
          workspace.requireEditable();
          return ok(workspace.saveDraft(actor, revision(request), elements(body.path("elements"))));
        }
        if ("POST".equals(request.method()) && path.endsWith("/relations")) {
          workspace.requireRelationBase(actor, body.path("pRev").asText());
          return ok(Map.of("pRev", body.path("pRev").asText()));
        }
        if ("POST".equals(request.method()) && path.endsWith("/relation-compare")) {
          // The fixture represents parser-rejected relations supplied by the relation owner.
          List<RelationComparison.ParsedRelation> rejected = new ArrayList<>();
          for (JsonNode expr : initial.path("relationExpressions")) {
            rejected.add(new RelationComparison.ParsedRelation("r-" + (rejected.size() + 1),
                expr.asText(), null, "表达式无法解析"));
          }
          return ok(workspace.compareRelations(actor, rejected, List.of()));
        }
        if ("POST".equals(request.method()) && path.endsWith("/proposition-compare")) {
          return ok(workspace.comparePropositions(actor,
              elements(initial.path("comparisonLeft")), elements(initial.path("comparisonRight")),
              comparisonParameters()));
        }
        if ("PUT".equals(request.method()) && path.endsWith("/teaching/consistency-weights")) {
          JsonNode config = body.path("weights");
          return ok(settings.configure(actor, decimal(config.path("element")), decimal(config.path("relation"))));
        }
        throw new IllegalArgumentException("Unsupported contract test route: " + request.method() + " " + path);
      } catch (PropositionViolation ex) {
        Integer status = statuses.get(ex.code());
        if (status == null) {
          throw new IllegalStateException("错误码未登记在平台契约：" + ex.code(), ex);
        }
        ObjectNode response = MAPPER.createObjectNode();
        ObjectNode error = response.putObject("error");
        error.put("code", ex.code()).put("message", ex.getMessage())
            .put("correlationId", "contract-" + initial.path("workId").asText());
        error.set("details", MAPPER.valueToTree(ex.details()));
        if (request.path().endsWith("/relation-compare") && "VALIDATION_FAILED".equals(ex.code())) {
          response.put("comparisonBlocked", true);
        }
        return new Response(status, response);
      }
    }

    @Override
    public JsonNode snapshot() {
      ObjectNode snapshot = MAPPER.createObjectNode();
      snapshot.set("work", MAPPER.valueToTree(workspace.snapshot()));
      snapshot.set("teachingWeights", MAPPER.valueToTree(settings.weights()));
      return snapshot;
    }

    private static Response ok(Object value) {
      return new Response(200, MAPPER.valueToTree(value));
    }
  }

  private static PropositionWorkspace.FreezePayload freezePayload(JsonNode body) {
    return new PropositionWorkspace.FreezePayload(body.path("confirmed").asBoolean(),
        body.path("submissionDigest").asText(null), body.path("reason").asText(),
        strings(body.path("guideClauses")));
  }

  private static long revision(Request request) {
    String match = request.headers().get("If-Match");
    return Long.parseLong(match.replace("\"", ""));
  }

  private static BigDecimal decimal(JsonNode node) {
    return node.isNumber() ? node.decimalValue() : null;
  }

  private static ConsistencyCalculator.Weights weights(JsonNode node) {
    if (node.isMissingNode() || node.isNull()) {
      return ConsistencyCalculator.Weights.defaults();
    }
    return new ConsistencyCalculator.Weights(decimal(node.path("element")), decimal(node.path("relation")));
  }

  private static List<String> strings(JsonNode list) {
    List<String> values = new ArrayList<>();
    for (JsonNode item : list) {
      values.add(item.asText());
    }
    return List.copyOf(values);
  }

  private static List<TextInterval> intervals(JsonNode list) {
    List<TextInterval> values = new ArrayList<>();
    for (JsonNode item : list) {
      values.add(new TextInterval(item.path("start16").asInt(), item.path("end16").asInt()));
    }
    return List.copyOf(values);
  }

  private static List<PropositionElement> elements(JsonNode list) {
    List<PropositionElement> values = new ArrayList<>();
    for (JsonNode item : list) {
      values.add(new PropositionElement(item.path("elementId").asText(),
          item.path("displayNo").asInt(), item.path("start16").asInt(), item.path("end16").asInt(),
          item.path("typeCode").asText(null), item.path("quoteHash").asText(),
          Set.copyOf(strings(item.path("flags"))),
          strings(item.path("sourceRefs").path("fromSubmissionIds"))));
    }
    return List.copyOf(values);
  }

  private static Map<String, Integer> loadErrorStatuses() {
    try {
      Map<String, Integer> statuses = new LinkedHashMap<>();
      for (JsonNode item : read("contracts/platform/errors.json").path("codes")) {
        statuses.put(item.path("code").asText(), item.path("httpStatus").asInt());
      }
      return Map.copyOf(statuses);
    } catch (Exception ex) {
      throw new IllegalStateException("Unable to load platform error catalog", ex);
    }
  }

  private static PropositionComparison.Parameters comparisonParameters() {
    try {
      JsonNode p = read("contracts/proposition/difference-rules.json").path("parameters");
      return new PropositionComparison.Parameters(
          p.path("alignmentScoreThreshold").path("default").asDouble(),
          p.path("boundaryToleranceChars").path("default").asInt(),
          p.path("unmatchedAlertRate").path("default").asDouble());
    } catch (Exception ex) {
      throw new IllegalStateException("Unable to load proposition comparison parameters", ex);
    }
  }
}
