package cn.edu.nju.legalargument.relationrender;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Teaching only. The host supplies a fresh transactional view for every operation. */
public final class LearningService {
    public interface Teaching {
        <T> T transaction(Function<View, T> request);
    }

    public interface View {
        String principal(); // authenticated session, never a query parameter
        Guide binding();
        List<Grant> effectiveGrants();
        Set<String> activeClasses();
        List<Example> published();
        List<Progress> ownProgress();
        void saveOwn(Progress progress, String idempotencyKey);
    }

    public record Guide(String gRev, String guideVersion, String dictionaryVersion,
                        boolean examplesAllowed, boolean progressAllowed) {}
    public record Version(String exampleId, String standardSetId, String sRev, String docId, String dRev, String gRev,
                          String cRev, String pRev, String rRev) {
        public Version {
            if (List.of(exampleId, standardSetId, sRev, docId, dRev, gRev, cRev, pRev, rRev)
                    .stream().anyMatch(String::isBlank)) throw new IllegalArgumentException();
        }
    }
    // null classId denotes an explicit personal grant only.
    public record Grant(String subject, String classId, Version version) {}
    public record Range(int start16, int end16) {}
    public record Item(String id, String typeCode, int start16, int end16, String quoteHash) {}
    public record Example(Version version, String title, String coordinateBasis, Range reasoningRange,
                          String reasoningText, List<Item> items, String svg) {
        public Example {
            if (!"REASONING_LOCAL".equals(coordinateBasis) || reasoningRange.start16 < 0
                    || reasoningRange.end16 - reasoningRange.start16 != reasoningText.length())
                throw new IllegalArgumentException();
            items = items.stream().sorted(Comparator.comparingInt(Item::start16)
                    .thenComparingInt(Item::end16).thenComparing(Item::id)).toList();
            if (items.stream().map(Item::id).distinct().count() != items.size())
                throw new IllegalArgumentException();
            MessageDigest sha;
            try {
                sha = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
            for (Item i : items) {
                if (i.start16 < 0 || i.start16 >= i.end16 || i.end16 > reasoningText.length()
                        || split(reasoningText, i.start16) || split(reasoningText, i.end16))
                    throw new IllegalArgumentException();
                byte[] quote = reasoningText.substring(i.start16, i.end16).getBytes(StandardCharsets.UTF_8);
                if (!HexFormat.of().formatHex(sha.digest(quote)).equals(i.quoteHash))
                    throw new IllegalArgumentException("quoteHash 与裁判理由局部引文不一致");
            }
        }
        private static boolean split(String s, int i) {
            return i > 0 && i < s.length() && Character.isSurrogatePair(s.charAt(i-1), s.charAt(i));
        }
    }
    public record Entries(String gRev, String guideVersion, String dictionaryVersion,
                          List<String> entries, List<String> availableActions) {}
    public record Summary(Version version, String title, long count) {}
    public record Occurrences(Version version, List<Item> items) {}
    public record Progress(String gRev, String entryKey, Version version, String itemId) {}

    public static final class Denied extends RuntimeException {
        public final int status;
        private Denied(int status, String code) { super(code); this.status = status; }
    }

    private final Teaching teaching;
    public LearningService(Teaching teaching) { this.teaching = teaching; }

    private static Denied hidden() { return new Denied(404, "NOT_VISIBLE"); }

    private record Scope(View view, Entries entries, List<Example> docs) {
        Example detail(String id) {
            return docs.stream().filter(d -> d.version.exampleId.equals(id))
                    .findFirst().orElseThrow(LearningService::hidden);
        }
        boolean visible(Progress p) {
            if (!entries.gRev.equals(p.gRev) || !entries.entries.contains(p.entryKey)) return false;
            if (p.version == null) return p.itemId == null;
            return docs.stream().anyMatch(d -> d.version.equals(p.version)
                    && (p.itemId == null || d.items.stream().anyMatch(i -> i.id.equals(p.itemId))));
        }
    }

    private <T> T read(String rev, boolean examples, Function<Scope,T> fn) {
        return teaching.transaction(v -> {
            String user = v.principal();
            if (user == null || user.isBlank()) throw new Denied(401, "UNAUTHENTICATED");
            Guide g = v.binding();
            if (g == null || !g.gRev.equals(rev) || (examples && !g.examplesAllowed)) throw hidden();
            List<String> tabs = g.examplesAllowed ? List.of("要素类型","关系类型","图示符号","示例文书")
                    : List.of("要素类型","关系类型","图示符号");
            Entries entries = new Entries(rev, g.guideVersion, g.dictionaryVersion, tabs,
                    g.progressAllowed ? List.of("GET","PUT") : List.of("GET"));
            if (!g.examplesAllowed) return fn.apply(new Scope(v, entries, List.of()));
            var classes = v.activeClasses();
            var grants = v.effectiveGrants().stream().filter(a -> user.equals(a.subject)
                    && (a.classId == null || classes.contains(a.classId)))
                    .map(Grant::version).filter(x -> rev.equals(x.gRev)).toList();
            var docs = v.published().stream().filter(d -> grants.contains(d.version))
                    .sorted(Comparator.comparing(d -> d.version.exampleId)).toList();
            if (docs.stream().map(d -> d.version.exampleId).distinct().count() != docs.size()) throw hidden();
            return fn.apply(new Scope(v, entries, docs));
        });
    }

    public Entries entries(String rev) { return read(rev, false, Scope::entries); }
    public Example detail(String rev, String id) { return read(rev, true, s -> s.detail(id)); }
    public Occurrences occurrences(String rev, String id, String typeCode) {
        Example d = detail(rev, id);
        return new Occurrences(d.version, d.items.stream().filter(i -> i.typeCode.equals(typeCode)).toList());
    }
    public List<Summary> examples(String rev, String typeCode) {
        return read(rev, true, s -> s.docs.stream().map(d -> new Summary(d.version, d.title,
                d.items.stream().filter(i -> typeCode == null || i.typeCode.equals(typeCode)).count())).toList());
    }
    public List<Summary> search(String rev, String q) {
        return read(rev, true, s -> s.docs.stream()
                .filter(d -> d.title.contains(q) || d.reasoningText.contains(q))
                .map(d -> new Summary(d.version, d.title, d.items.size())).toList());
    }
    public List<Progress> progress(String rev) {
        return read(rev, false, s -> s.view.ownProgress().stream().filter(s::visible).toList());
    }
    public void save(Progress p, String key) {
        read(p.gRev, false, s -> {
            if (!s.visible(p)) throw hidden();
            if (!s.entries.availableActions.contains("PUT")) throw new Denied(403, "SCOPE_DENIED");
            if (key == null || key.isBlank()) throw new Denied(422, "INVALID_OPERAND");
            s.view.saveOwn(p, key);
            return null;
        });
    }
}
