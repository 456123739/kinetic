package com.kinetic.hitbox;

import java.util.Map;

/**
 * 动画表达式求值：只覆盖内置资源实际用到的语法，其它一律抛错由上层判为"不支持"。
 *
 * <p>为什么不继续用正则：内置 {@code prone} 层里同时出现
 * {@code 70.0*kinetic.prone_roll}、{@code (1.3075)*math.pow(kinetic.prone_roll,0.2500)}、
 * {@code bone_rot('X').x*(1-roll)+(-20.0)*roll} 三种形态。早先用正则只认最后一种，
 * 前两种会静默变成 0——结果是"匍匐基形"里根本没有侧滚，形状与画面对不上，而所有测试仍然全绿。
 *
 * <p>支持：数值、四则运算、括号、{@code kinetic.bone_rot('X').a}、{@code kinetic.prone_roll}、
 * {@code kinetic.head_yaw}/{@code head_pitch}（恒为 0，头部朝向不属于身体轮廓）、
 * {@code math.pow}/{@code math.min}/{@code math.max}（{@code math.pi} 未实现，遇到会按未知函数报错）。
 */
final class PoseExpression {

    /** 读上游骨骼角度；骨骼不存在时返回 null。 */
    interface BoneLookup {
        double[] rotationOf(String bone);
    }

    private final String text;
    private final BoneLookup bones;
    private final double progress;
    private final double headYaw;
    private final double headPitch;
    private int at;

    PoseExpression(String text, BoneLookup bones, double progress, double headYaw, double headPitch) {
        this.text = text;
        this.bones = bones;
        this.progress = progress;
        this.headYaw = headYaw;
        this.headPitch = headPitch;
    }

    /** 求值；任何不认识的写法都抛 {@link IllegalArgumentException}。 */
    double evaluate() {
        double value = sum();
        skip();
        if (at != text.length()) {
            throw new IllegalArgumentException("trailing input at " + at + ": " + text);
        }
        return value;
    }

    private double sum() {
        double value = product();
        while (true) {
            skip();
            if (eat('+')) {
                value += product();
            } else if (eat('-')) {
                value -= product();
            } else {
                return value;
            }
        }
    }

    private double product() {
        double value = unary();
        while (true) {
            skip();
            if (eat('*')) {
                value *= unary();
            } else if (eat('/')) {
                value /= unary();
            } else {
                return value;
            }
        }
    }

    private double unary() {
        skip();
        if (eat('-')) {
            return -unary();
        }
        return atom();
    }

    private double atom() {
        skip();
        if (eat('(')) {
            double value = sum();
            if (!eat(')')) {
                throw new IllegalArgumentException("missing ) in " + text);
            }
            return value;
        }
        if (at < text.length() && (Character.isDigit(text.charAt(at)) || text.charAt(at) == '.')) {
            int begin = at;
            while (at < text.length()
                    && (Character.isDigit(text.charAt(at)) || text.charAt(at) == '.')) {
                at++;
            }
            return Double.parseDouble(text.substring(begin, at));
        }
        String name = ident();
        if (name.equals("math")) {
            if (!eat('.')) {
                throw new IllegalArgumentException("math. expected");
            }
            String fn = ident();
            if (!eat('(')) {
                throw new IllegalArgumentException("missing ( after math." + fn);
            }
            double a = sum();
            if (!eat(',')) {
                throw new IllegalArgumentException("missing , in math." + fn);
            }
            double b = sum();
            if (!eat(')')) {
                throw new IllegalArgumentException("missing ) in math." + fn);
            }
            return switch (fn) {
                case "pow" -> Math.pow(a, b);
                case "min" -> Math.min(a, b);
                case "max" -> Math.max(a, b);
                default -> throw new IllegalArgumentException("math." + fn);
            };
        }
        if (name.equals("kinetic")) {
            if (!eat('.')) {
                throw new IllegalArgumentException("kinetic. expected");
            }
            String member = ident();
            if (member.equals("bone_rot")) {
                if (!eat('(') || !eat('\'')) {
                    throw new IllegalArgumentException("bone_rot( expected");
                }
                int begin = at;
                while (at < text.length() && text.charAt(at) != '\'') {
                    at++;
                }
                String bone = text.substring(begin, at);
                if (!eat('\'') || !eat(')') || !eat('.')) {
                    throw new IllegalArgumentException("bone_rot('X'). expected");
                }
                char axis = text.charAt(at++);
                double[] rot = bones == null ? null : bones.rotationOf(bone);
                if (rot == null) {
                    // 骨骼不在形状里：按 0 处理是安全的，因为它本来就不参与轮廓。
                    return 0;
                }
                return switch (axis) {
                    case 'x' -> rot[0];
                    case 'y' -> rot[1];
                    case 'z' -> rot[2];
                    default -> throw new IllegalArgumentException("axis " + axis);
                };
            }
            return switch (member) {
                case "prone_roll" -> progress;
                case "head_yaw" -> headYaw;
                case "head_pitch" -> headPitch;
                default -> throw new IllegalArgumentException("kinetic." + member);
            };
        }
        throw new IllegalArgumentException("unknown identifier " + name);
    }

    private String ident() {
        int begin = at;
        while (at < text.length()) {
            char c = text.charAt(at);
            if (Character.isLetterOrDigit(c) || c == '_') {
                at++;
            } else {
                break;
            }
        }
        if (begin == at) {
            throw new IllegalArgumentException("expected identifier at " + at + " in " + text);
        }
        return text.substring(begin, at);
    }

    private void skip() {
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) {
            at++;
        }
    }

    private boolean eat(char c) {
        skip();
        if (at < text.length() && text.charAt(at) == c) {
            at++;
            return true;
        }
        return false;
    }

    /** 便于上层把"不认识"与"数值为 0"区分开。 */
    static boolean isBlank(Map<String, String> unsupported) {
        return unsupported.isEmpty();
    }
}
