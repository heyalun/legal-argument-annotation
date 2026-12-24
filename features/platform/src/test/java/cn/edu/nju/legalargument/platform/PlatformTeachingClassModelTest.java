package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.platform.db.PlatformStateCodec;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.kernel.TeachingGrant;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

/** 教学班级/成员模型随 PlatformStore 运行态持久化往返（V2 platform_store_state JSON 快照）。 */
class PlatformTeachingClassModelTest {

  @Test
  void classGroupsAndMembersRoundTripThroughStateCodec() {
    PlatformStore original = new PlatformStore();
    original.putClassGroup(new ClassGroup("CLASS_A", "班级A", "u_teacher"));
    original.putClassMember(new ClassMember("CLASS_A", "u_student", true));
    original.putClassMember(new ClassMember("CLASS_A", "u_left", false));
    original.putClassMember(new ClassMember("CLASS_A", "u_granted", false, false));
    original.putRelease(new Release("l_a_01", "CLASS_A", "练习"));
    original.putGrant(
        new TeachingGrant(
            "grant_1",
            "CLASS_A",
            "u_granted",
            "CLASS_MEMBER",
            "u_teacher",
            "2026-12-24T08:00:00Z",
            true,
            null,
            null,
            "授予",
            null,
            1));

    ObjectMapper mapper = JsonMapper.builder().findAndAddModules().build();
    PlatformStateCodec codec = new PlatformStateCodec(mapper);
    String json = codec.encode(original.exportState());

    PlatformStore restored = new PlatformStore();
    restored.restoreState(codec.decode(json));
    assertEquals(original.snapshot(), restored.snapshot());
    assertEquals("u_teacher", restored.classGroup("CLASS_A").teacherId());
    assertTrue(restored.isActiveClassMember("CLASS_A", "u_student"));
    assertFalse(restored.isActiveClassMember("CLASS_A", "u_left"));
    assertTrue(restored.isActiveClassMember("CLASS_A", "u_granted"));
    assertTrue(restored.hasActiveGrant("CLASS_A", "u_granted"));
    assertEquals("grant_1", restored.grant("grant_1").grantId());
    assertEquals("\"1\"", restored.grant("grant_1").etag());
    assertEquals("练习", restored.release("l_a_01").title());
  }
}
