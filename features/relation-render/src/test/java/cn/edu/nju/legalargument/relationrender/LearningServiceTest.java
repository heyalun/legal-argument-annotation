package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.LearningService.*;
import java.util.*;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LearningServiceTest implements Teaching, View {
    static final String HASH = "33e3580c093111e1c4cac922872c40371f7896bb3fa4e23be5840bd1834fc622";
    String user = "u";
    Guide guide = new Guide("g","v1.2","v1.4",true,true);
    Version version = new Version("a","set","s","doc","d","g","c","p","r");
    Example doc = new Example(version,"标题","REASONING_LOCAL",new Range(65,69),"😀甲甲",
            List.of(new Item("b","SF",3,4,HASH),new Item("a","SF",2,3,HASH)),"");
    List<Grant> grants = List.of(new Grant("u","1",version));
    Map<String,List<Progress>> saved = new HashMap<>();
    LearningService service = new LearningService(this);
    Progress pos = new Progress("g","示例文书",version,"b");

    public <T> T transaction(Function<View,T> f) { return f.apply(this); }
    public Guide binding() { return guide; }
    public String principal() { return user; }
    public List<Example> published() { return List.of(doc); }
    public List<Grant> effectiveGrants() { return grants; }
    public Set<String> activeClasses() { return Set.of("1"); }
    public List<Progress> ownProgress() { return saved.getOrDefault(user,List.of()); }
    public void saveOwn(Progress p,String key) { saved.put(user,List.of(p)); }

    void denied(int status, Runnable r) {
        assertEquals(status,assertThrows(Denied.class,r::run).status);
    }
    void invisible() {
        assertTrue(service.examples("g",null).isEmpty());
        assertTrue(service.search("g","甲").isEmpty());
        assertTrue(service.progress("g").isEmpty());
        denied(404,()->service.detail("g","a"));
        denied(404,()->service.occurrences("g","a","SF"));
        denied(404,()->service.save(pos,"k"));
    }
    @Test void authorization() {
        user = null;
        denied(401,()->service.detail("unknown","a"));
        user = "teacher";
        invisible();
        user = "u";
        grants = List.of(new Grant(user,"2",version));
        invisible();
        grants = List.of(new Grant(user,null,new Version("a","set","old","doc","d","g","c","p","r")));
        invisible();
        assertTrue(saved.isEmpty());
    }
    @Test void positions() {
        assertEquals(4,service.entries("g").entries().size());
        assertEquals(2,service.examples("g","SF").get(0).count());
        assertEquals(1,service.search("g","甲").size());
        assertEquals(List.of(2,3),service.occurrences("g","a","SF").items().stream().map(Item::start16).toList());
        assertTrue(service.occurrences("g","a","GF").items().isEmpty());
        denied(404,()->service.detail("g","unknown"));
        denied(404,()->service.entries("old"));
        assertThrows(IllegalArgumentException.class,()->new Example(version,"","REASONING_LOCAL",
                doc.reasoningRange(),doc.reasoningText(),List.of(new Item("a","SF",1,2,HASH)),""));
    }
    @Test void rejectWrongDocumentAndTamperedQuote() {
        for (Version other : List.of(
                new Version("a","set","s","other","d","g","c","p","r"),
                new Version("a","set","s","doc","old","g","c","p","r"))) {
            grants = List.of(new Grant(user,null,other));
            invisible();
        }
        for (String hash : List.of("0".repeat(64), HASH.toUpperCase(Locale.ROOT), "")) {
            assertThrows(IllegalArgumentException.class, () -> new Example(version, "标题",
                    "REASONING_LOCAL", doc.reasoningRange(), doc.reasoningText(),
                    List.of(new Item("a","SF",2,3,hash)), ""));
        }
    }
    @Test void revoke() {
        service.save(pos,"k");
        assertEquals(List.of(pos),service.progress("g"));
        user = "other";
        grants = List.of(new Grant(user,null,version));
        assertTrue(service.progress("g").isEmpty());
        user = "u";
        invisible();
        guide = new Guide("g","v1.2","v1.4",false,false);
        assertEquals(3,service.entries("g").entries().size());
        denied(404,()->service.examples("g",null));
        denied(403,()->service.save(new Progress("g","要素类型",null,null),"k"));
    }
}
