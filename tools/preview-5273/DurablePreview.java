package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.input.*;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.teaching.*;
import com.fasterxml.jackson.annotation.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.security.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

// Local classroom preview only. All requests share one in-memory instance and one commit boundary.
@Component
@org.springframework.scheduling.annotation.EnableScheduling
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public final class DurablePreview extends OncePerRequestFilter {
  private final PlatformStore platform;
  private final PlatformStateCodec codec;
  private final InMemoryInputPlatformFacade input;
  private final TeachingPracticeFacade practice;
  private final PlatformLearningService learning;
  private final PlatformTeachingComparisonService comparison;
  private final ObjectMapper json;
  private final Path backups = Path.of("backups");
  private final String password = Objects.requireNonNull(System.getenv("PREVIEW_DB_PASSWORD"));
  private final String slot = System.getProperty("preview.slot","main");
  private boolean ready;
  private long revision;
  private byte[] committed;
  private Connection db;

  @Override
  public synchronized void destroy() {
    ready=false;
    try {if(db!=null) db.close();} catch(SQLException ex){logger.warn("Database close failed",ex);}
  }

  @JsonAutoDetect(fieldVisibility=JsonAutoDetect.Visibility.ANY)
  private abstract static class CutFields {}

  public DurablePreview(PlatformStore store, PlatformStateCodec codec, InputPlatformFacade input,
      TeachingPracticeFacade practice, PlatformLearningService learning,
      PlatformTeachingComparisonService comparison, ObjectMapper mapper) {
    this.platform=store; this.codec=codec; this.input=(InMemoryInputPlatformFacade)input;
    this.practice=practice; this.learning=learning; this.comparison=comparison;
    json=mapper.copy().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    json.addMixIn(InMemoryInputPlatformFacade.WorkCutState.class,CutFields.class);
    if(!Set.of("main","check","bindingtest").contains(slot))throw new IllegalArgumentException("slot");
  }

  private byte[] dump() throws IOException {
    ObjectNode all=json.createObjectNode().put("version",1);
    all.set("platform",codec.encodeNode(platform.exportState()));
    all.set("input",json.valueToTree(input.localState()));
    all.set("practice",json.valueToTree(practice.exportState()));
    all.set("learning",json.valueToTree(learning.localState()));
    all.set("comparison",json.valueToTree(comparison.localState()));
    return json.writeValueAsBytes(all);
  }

  private void restore(byte[] bytes,boolean initial) throws IOException {
    JsonNode all=json.readTree(bytes);
    if(all.required("version").asInt()!=1)throw new IOException("Unsupported snapshot");
    platform.restoreState(codec.decodeNode(all.required("platform")));
    input.loadLocal(json.treeToValue(all.required("input"), InMemoryInputPlatformFacade.LocalState.class));
    practice.restoreState(json.treeToValue(all.required("practice"),TeachingPracticeFacade.PracticeState.class));
    if(!initial || all.has("learning"))
      learning.loadLocal(json.treeToValue(all.required("learning"),PlatformLearningService.LearningState.class));
    if(!initial || all.has("comparison"))
      comparison.loadLocal(json.treeToValue(all.required("comparison"),PlatformTeachingComparisonService.LocalState.class));
    if(platform.actors().isEmpty())throw new IOException("Empty account directory");
  }

  private static String checksum(byte[] b) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
  }

  @EventListener(ApplicationReadyEvent.class)
  public synchronized void boot(ApplicationReadyEvent event) throws Exception {
    if (event.getApplicationContext().getBean(PlatformDatabaseBootstrap.class).connected()) {
      throw new IllegalStateException("The local preview cannot be combined with a deployment database");
    }
    db=DriverManager.getConnection("jdbc:postgresql://127.0.0.1:55473/postgres?connectTimeout=5&socketTimeout=15","preview",password);
    try(Statement q=db.createStatement()){
      try(ResultSet r=q.executeQuery("select pg_try_advisory_lock("+(slot.equals("main")?527301:527302)+")")){
        if(!r.next()||!r.getBoolean(1))throw new SQLException("Another server owns this snapshot");
      }
      q.executeUpdate("create table if not exists preview_state (slot text not null, rev bigint not null, payload bytea not null, sha text not null, saved_at timestamptz default now(), primary key(slot,rev))");
    }
    try(PreparedStatement q=db.prepareStatement("select rev,payload,sha from preview_state where slot=? order by rev desc limit 1")){
      q.setString(1,slot);
      try(ResultSet r=q.executeQuery()){
        if(r.next()){
          revision=r.getLong(1);
          byte[] state=r.getBytes(2);
          if(!checksum(state).equals(r.getString(3)))throw new IOException("Database snapshot checksum mismatch");
          restore(state,false);
          committed=dump();
        } else {
          if(!Boolean.getBoolean("preview.initialize"))throw new IOException("Missing database snapshot. Explicit import required.");
          Path path=Path.of(System.getProperty("preview.seed","seed.json"));
          if(path.toString().endsWith(".gz")){
            try(var decoded=new GZIPInputStream(Files.newInputStream(path))){restore(decoded.readAllBytes(),false);}
          } else restore(Files.readAllBytes(path),true);
          byte[] first=dump();
          restore(first,false);
          save(dump());
        }
      }
    }
    String repair = System.getProperty("preview.repairBinding");
    if (repair != null && platform.propositionBinding(repair) == null) {
      var context = event.getApplicationContext();
      cn.edu.nju.legalargument.platform.web.PreviewBindingRecovery.repair(
          repair, platform, input,
          context.getBean(cn.edu.nju.legalargument.platform.kernel.PlatformKernel.class),
          context.getBean(cn.edu.nju.legalargument.platform.web.PlatformCommandController.class));
      restore(dump(),false);
      if(platform.propositionBinding(repair)==null) throw new IOException("Binding recovery failed");
      save(dump());
    }
    backup();
    ready=true;
    logger.info("DURABLE_READY "+slot+" revision="+revision);
  }

  private void save(byte[] bytes) throws Exception {
    db.setAutoCommit(false);
    try(PreparedStatement q=db.prepareStatement("insert into preview_state(slot,rev,payload,sha) values(?,?,?,?)");
        PreparedStatement prune=db.prepareStatement("delete from preview_state where slot=? and rev<=?")){
      q.setString(1,slot); q.setLong(2,revision+1); q.setBytes(3,bytes); q.setString(4,checksum(bytes));
      q.executeUpdate();
      prune.setString(1,slot); prune.setLong(2,revision+1-20); prune.executeUpdate();
      db.commit();
      revision++; committed=bytes;
    } catch(Exception failure){
      db.rollback(); throw failure;
    } finally { db.setAutoCommit(true); }
  }

  private void archive(String name) throws IOException {
    Path target=backups.resolve(slot+"-"+name+".json.gz");
    Path temp=Files.createTempFile(backups,"pending-",".tmp");
    try {
      try(var out=new GZIPOutputStream(Files.newOutputStream(temp))){out.write(committed);}
      try(var ch=FileChannel.open(temp, StandardOpenOption.WRITE)){ch.force(true);}
      Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    } finally {Files.deleteIfExists(temp);}
  }

  @org.springframework.scheduling.annotation.Scheduled(cron="0 5 0 * * *")
  public synchronized void dailyBackup() throws IOException {
    if(ready)backup();
  }

  private void backup() throws IOException {
    Files.createDirectories(backups);
    archive("latest");
    archive(LocalDate.now().toString());
    try(var files=Files.newDirectoryStream(backups,slot+"-????-??-??.json.gz")){
      for(Path p:files){
        String date=p.getFileName().toString().substring(slot.length()+1,slot.length()+11);
        if(LocalDate.parse(date).isBefore(LocalDate.now().minusDays(29)))Files.deleteIfExists(p);
      }
    }
  }

  @Override protected boolean shouldNotFilter(HttpServletRequest req){
    return !req.getRequestURI().startsWith("/api/");
  }

  private void unavailable(HttpServletResponse res) throws IOException {
    res.reset(); res.setStatus(503); res.setContentType("application/json;charset=UTF-8");
    res.getWriter().write("{\"error\":{\"code\":\"WRITE_UNAVAILABLE\",\"message\":\"数据库连接或写入异常，请重启服务后核对保存结果。\"}}");
  }

  @Override protected synchronized void doFilterInternal(HttpServletRequest req,HttpServletResponse res,
        FilterChain chain) throws ServletException,IOException {
    if(!ready){unavailable(res);return;}
    var buffer=new ContentCachingResponseWrapper(res);
    try {
      if(!db.isValid(3))throw new SQLException("lost database session");
      chain.doFilter(req,buffer);
      byte[] next=dump();
      if(!Arrays.equals(next,committed)){
        save(next);
        try {backup();} catch(IOException failure){logger.error("Daily backup unavailable; database committed",failure);}
      }
    } catch(Exception failure){
      logger.error("Preview request failed",failure);
      try {restore(committed,false);ready=db.isValid(2) && !(failure instanceof SQLException);}
      catch(Exception rollback){ready=false;logger.error("Reload required",rollback);}
      unavailable(res);return;
    }
    buffer.copyBodyToResponse();
  }
}
