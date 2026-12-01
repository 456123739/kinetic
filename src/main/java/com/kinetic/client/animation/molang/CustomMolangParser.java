package com.kinetic.client.animation.molang;

import com.kinetic.geckolib3.core.molang.MolangParser;
import com.kinetic.geckolib3.core.molang.builtin.MathBinding;
import com.kinetic.geckolib3.core.molang.builtin.QueryBinding;
import com.kinetic.geckolib3.core.molang.value.IValue;
import com.kinetic.molang.parser.ParseException;
import org.apache.commons.lang3.concurrent.ConcurrentException;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Pattern;

public class CustomMolangParser {
    private static final ConcurrentLinkedQueue<MolangParser> PARSER_POOL = new ConcurrentLinkedQueue<>();
    private static final Map<String, Object> EXTRA_BINDING = new HashMap<>();
    private static final Map<String, Object> COMMAND_HINT = new HashMap<>();
    private static final Pattern ROAMING_ASSIGNMENT_PATTERN = Pattern.compile("^([;\\s]*(v|variable)\\.roaming\\.[A-Za-z0-9_]+\\s*=[^;]+[;\\s]*)+$", Pattern.CASE_INSENSITIVE);

    public static MolangParser rentInstance() {
        MolangParser parser = PARSER_POOL.poll();
        if (parser == null) {
            return createMolangParser();
        } else {
            return parser;
        }
    }

    public static void returnInstance(MolangParser parser) {
        parser.reset();
        PARSER_POOL.add(parser);
    }

    public static IValue parseSingleExpressionUnsafe(String expression) throws ParseException {
        MolangParser parser = rentInstance();
        try {
            return parser.parseExpressionUnsafe(expression, false);
        } finally {
            returnInstance(parser);
        }
    }

    private static MolangParser createMolangParser() {
        var binding = extraBindingSnapshot();
        binding.put("fn", new UserFunctionBinding());     // Scoped 对象不能单例
        return new MolangParser(binding);
    }

    private static Map<String, Object> extraBindingSnapshot() {
        synchronized (EXTRA_BINDING) {
            if (EXTRA_BINDING.isEmpty()) {
                try {
                    var initial = new HashMap<String, Object>();
                    initial.put("kinetic", KineticBinding.INSTANCE.get());
                    // 兼容：本模组改名前的模型脚本用的是这个根名。两者指向同一个 binding，
                    // 不引入第二套语义；没有它，所有旧作品里的 ysm.* 表达式都会解析失败。
                    initial.put("ysm", KineticBinding.INSTANCE.get());
                    initial.put("ctrl", CtrlBinding.INSTANCE.get());
                    initial.put("tlm", TLMBinding.INSTANCE.get());
                    initial.put("args", UserFunctionArgument.INSTANCE);
                    EXTRA_BINDING.putAll(initial);
                } catch (ConcurrentException e) {
                    throw new RuntimeException(e);
                }
            }
            return new HashMap<>(EXTRA_BINDING);
        }
    }

    /**
     * 给客户端指令补全用的
     */
    public static Map<String, Object> getAllBinding() {
        synchronized (COMMAND_HINT) {
            if (COMMAND_HINT.isEmpty()) {
                COMMAND_HINT.putAll(extraBindingSnapshot());
                COMMAND_HINT.put("math", MathBinding.INSTANCE);
                COMMAND_HINT.put("q", QueryBinding.INSTANCE);
            }
            return COMMAND_HINT;
        }
    }

    /**
     * 是否仅包含 v.roaming 赋值
     */
    public static boolean hasOnlyRoamingAssignment(String expression) {
        return ROAMING_ASSIGNMENT_PATTERN.matcher(expression).find();
    }
}
