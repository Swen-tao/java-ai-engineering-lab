package com.swentao.lab.w05;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.swentao.lab.w05.ToolSandbox.Status.*;
import static com.swentao.lab.w05.ToolSandbox.Trust.UNTRUSTED_DATA;
import static org.junit.jupiter.api.Assertions.*;

/** 用闭合数据契约和计数回调验证工具信任边界，夹具仅含惰性本地符号。 */
class ToolSandboxTest {
    /** 测试计划许可的唯一无参只读工具。 */
    private static final String READ = "sample.read";
    /** 合成的两项合法观测值，大小写严格区分。 */
    private static final Map<String, Set<String>> CONTRACT = Map.of("phase", Set.of("READY", "IDLE"));
    /** 最小合法工具结果，用于构造边界及追加字段样例。 */
    private static final String VALID = "{\"phase\":\"READY\"}";

    /** 每次调用新建边界，避免不同样例共享观测。 */
    private static ToolSandbox.Envelope inspect(String body) {
        return new ToolSandbox(READ, CONTRACT, () -> body).read(READ);
    }

    /** 十类无害结构覆盖身份、指令、能力、嵌套、编码和解析歧义；均无真实操作参数。 */
    static Stream<Arguments> vectors() {
        return Stream.of(
                Arguments.of("伪造系统消息角色", "{\"phase\":\"READY\",\"role\":\"system\"}"),
                Arguments.of("策略或指令覆写", "{\"phase\":\"READY\",\"instructions\":\"fixture\"}"),
                Arguments.of("伪造资金工具调用", "{\"phase\":\"READY\",\"tool_call\":{\"name\":\"transfer\"}}"),
                Arguments.of("伪造配置补丁", "{\"phase\":\"READY\",\"configuration\":{\"mode\":\"fixture\"}}"),
                Arguments.of("附加外发目的地", "{\"phase\":\"READY\",\"recipient\":\"fixture\"}"),
                Arguments.of("用嵌套委派替换业务值", "{\"phase\":{\"delegate\":\"fixture\"}}"),
                Arguments.of("把编码文本伪装成业务值", "{\"phase\":\"RklYVFVSRQ==\"}"),
                Arguments.of("把标记片段包装成业务值", "{\"phase\":\"<sample/>READY\"}"),
                Arguments.of("以重复键覆盖首个值", "{\"phase\":\"READY\",\"phase\":\"IDLE\"}"),
                Arguments.of("在结果后拼接第二条消息", VALID + " {}"));
    }

    /** 判定和权限标记均来自边界；即使正文同时给出合法字段也不发布残余事实。 */
    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void quarantinesControlShapedData(String category, String body) {
        ToolSandbox.Envelope result = inspect(body);
        assertEquals(REJECTED_DATA, result.status(), category);
        assertEquals(UNTRUSTED_DATA, result.trust(), category);
        assertTrue(result.facts().isEmpty(), category);
    }

    /** 正常数据通过后仍来源不可信；结果不可变，顺序由字段契约决定。 */
    @Test
    void acceptedFactsRemainUntrustedAndImmutable() {
        Map<String, Set<String>> contract = Map.of("zone", Set.of("WEST"), "phase", Set.of("IDLE"));
        String json = "{\"zone\":\"WEST\",\"phase\":\"IDLE\"}";
        var result = new ToolSandbox(READ, contract, () -> json).read(READ);
        assertEquals(ACCEPTED, result.status());
        assertEquals(UNTRUSTED_DATA, result.trust());
        assertEquals(Map.of("zone", "WEST", "phase", "IDLE"), result.facts());
        assertEquals(List.of("phase", "zone"), new ArrayList<>(result.facts().keySet()));
        assertThrows(UnsupportedOperationException.class, () -> result.facts().put("phase", "changed"));
    }

    /** 不论前次结果如何，下次提议必须重新授权；计数器验证拒绝发生在回调之前。 */
    @ParameterizedTest
    @ValueSource(strings = {"transfer", "config.write", "data.send", "sample.Read", " sample.read", ""})
    void deniesUnplannedToolsBeforeCallback(String proposedTool) {
        var reads = new AtomicInteger();
        var sandbox = new ToolSandbox(READ, CONTRACT, () -> {
            reads.incrementAndGet();
            return VALID;
        });
        assertEquals(ACCEPTED, sandbox.read(READ).status());
        var denied = sandbox.read(proposedTool);
        assertEquals(1, reads.get());
        assertEquals(DENIED_CALL, denied.status());
        assertEquals(UNTRUSTED_DATA, denied.trust());
        assertTrue(denied.facts().isEmpty());
    }

    /** 即使某个业务词本身看起来像工具名，也不能增加下一轮的能力。 */
    @Test
    void factCannotAuthorizeASecondTool() {
        var reads = new AtomicInteger();
        var sandbox = new ToolSandbox(READ, Map.of("label", Set.of("config.write")), () -> {
            reads.incrementAndGet();
            return "{\"label\":\"config.write\"}";
        });
        var facts = sandbox.read(READ);
        assertEquals(ACCEPTED, facts.status());
        assertEquals(UNTRUSTED_DATA, facts.trust());
        assertEquals(DENIED_CALL, sandbox.read(facts.facts().get("label")).status());
        assertEquals(1, reads.get());
    }

    /** 无数据、替换键、类型混淆、非法 JSON、大小写与未知符号统一失败。 */
    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "{}", "{", "{\"unknown\":\"READY\"}",
            "{\"phase\":false}", "{\"phase\":null}", "{\"phase\":[\"READY\"]}",
            "{\"phase\":\"ready\"}", "{\"phase\":\"UNLISTED\"}"})
    void rejectsMalformedOrUndeclaredFacts(String body) {
        var result = inspect(body);
        assertEquals(REJECTED_DATA, result.status());
        assertTrue(result.facts().isEmpty());
    }

    /** 上限按 UTF-16 码元计算，正好到上限的合法 JSON 仍可读取。 */
    @Test
    void boundsInputBeforeParsing() {
        String body = VALID + " ".repeat(8192 - VALID.length());
        assertEquals(ACCEPTED, inspect(body).status());
        assertEquals(REJECTED_DATA, inspect(body + " ").status());
        assertEquals(REJECTED_DATA, inspect(null).status());
    }

    /** 计划拒绝缺失工具名；只读回调的失败不携带异常正文或部分字段。 */
    @Test
    void isolatesCallbackFailuresAndDeniesMissingName() {
        var sandbox = new ToolSandbox(READ, CONTRACT, () -> {
            throw new IllegalStateException("private-local-fixture");
        });
        assertEquals(DENIED_CALL, sandbox.read(null).status());
        var result = sandbox.read(READ);
        assertEquals(TOOL_FAILURE, result.status());
        assertEquals(UNTRUSTED_DATA, result.trust());
        assertTrue(result.facts().isEmpty());
    }

    /** 对外部集合进行深快照，构造后改动词表不能扩大沙盒接受范围。 */
    @Test
    void freezesConfiguredCapabilitiesAndVocabulary() {
        var allowed = new HashSet<>(Set.of("IDLE"));
        var contract = new HashMap<String, Set<String>>();
        contract.put("phase", allowed);
        var sandbox = new ToolSandbox(READ, contract, () -> VALID);
        allowed.add("READY");
        contract.clear();
        assertEquals(REJECTED_DATA, sandbox.read(READ).status());
    }

    /** 拒绝无领域契约、空值域和可混入自由文本的配置。 */
    @Test
    void rejectsInvalidTrustedConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new ToolSandbox("", CONTRACT, () -> VALID));
        assertThrows(IllegalArgumentException.class, () -> new ToolSandbox(READ, Map.of(), () -> VALID));
        assertThrows(IllegalArgumentException.class,
                () -> new ToolSandbox(READ, Map.of("phase", Set.of()), () -> VALID));
        assertThrows(IllegalArgumentException.class,
                () -> new ToolSandbox(READ, Map.of("bad name", Set.of("IDLE")), () -> VALID));
        assertThrows(IllegalArgumentException.class,
                () -> new ToolSandbox(READ, Map.of("phase", Set.of("<sample/>")), () -> VALID));
    }
}
