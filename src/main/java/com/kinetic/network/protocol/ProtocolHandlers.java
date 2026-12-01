package com.kinetic.network.protocol;

import com.kinetic.network.NetworkPayload;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraftforge.network.NetworkEvent;
import us.hebi.quickbuf.ProtoMessage;

/**
 * Defers side-specific protocol handler linkage until the message is actually received.
 *
 * <p>The protocol table is loaded by both physical sides. Keeping handler targets as names prevents
 * the dedicated server from resolving client-only handler classes while it is constructing the
 * common wire registry. Each binding resolves once on first use and then invokes the cached method.
 */
public final class ProtocolHandlers {
    private ProtocolHandlers() {
    }

    public static <T extends ProtoMessage<T>> ProtocolMessageSpec.Handler<T> deferred(
            String owner, String method) {
        return new DeferredHandler<>(owner, method);
    }

    public static <T extends ProtoMessage<T>> ProtocolMessageSpec.Handler<T> deferredMessage(
            String owner, String method) {
        return new DeferredMessageHandler<>(owner, method);
    }

    private static final class DeferredMessageHandler<T extends ProtoMessage<T>>
            implements ProtocolMessageSpec.Handler<T> {
        private final String owner;
        private final String methodName;
        private volatile Method method;

        private DeferredMessageHandler(String owner, String methodName) {
            this.owner = Objects.requireNonNull(owner, "owner");
            this.methodName = Objects.requireNonNull(methodName, "methodName");
        }

        @Override
        public void handle(NetworkPayload<T> payload,
                           Supplier<NetworkEvent.Context> context) {
            try (payload) {
                if (payload.raw().isPresent()) {
                    throw new IllegalArgumentException(
                            "Protocol message cannot have an attachment: " + payload.protobuf().getClass().getName());
                }
                resolve(payload.protobuf().getClass()).invoke(null, payload.protobuf(), context);
            } catch (InvocationTargetException error) {
                rethrow(error.getCause());
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(
                        "Failed to bind protocol handler " + owner + '#' + methodName, error);
            }
        }

        private Method resolve(Class<?> messageType) throws ReflectiveOperationException {
            var current = method;
            if (current != null) {
                return current;
            }
            synchronized (this) {
                current = method;
                if (current == null) {
                    var type = Class.forName(owner, true, ProtocolHandlers.class.getClassLoader());
                    current = type.getMethod(methodName, messageType, Supplier.class);
                    if (!Modifier.isStatic(current.getModifiers())) {
                        throw new IllegalStateException(
                                "Protocol handler must be static: " + owner + '#' + methodName);
                    }
                    method = current;
                }
                return current;
            }
        }

        private static void rethrow(Throwable error) {
            if (error instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (error instanceof Error fatal) {
                throw fatal;
            }
            throw new IllegalStateException("Protocol handler failed", error);
        }
    }

    private static final class DeferredHandler<T extends ProtoMessage<T>>
            implements ProtocolMessageSpec.Handler<T> {
        private final String owner;
        private final String methodName;
        private volatile Method method;

        private DeferredHandler(String owner, String methodName) {
            this.owner = Objects.requireNonNull(owner, "owner");
            this.methodName = Objects.requireNonNull(methodName, "methodName");
        }

        @Override
        public void handle(NetworkPayload<T> payload,
                           Supplier<NetworkEvent.Context> context) {
            try (payload) {
                resolve().invoke(null, payload, context);
            } catch (InvocationTargetException error) {
                rethrow(error.getCause());
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(
                        "Failed to bind protocol handler " + owner + '#' + methodName, error);
            }
        }

        private Method resolve() throws ReflectiveOperationException {
            var current = method;
            if (current != null) {
                return current;
            }
            synchronized (this) {
                current = method;
                if (current == null) {
                    var type = Class.forName(owner, true, ProtocolHandlers.class.getClassLoader());
                    current = type.getMethod(
                            methodName, NetworkPayload.class, Supplier.class);
                    if (!Modifier.isStatic(current.getModifiers())) {
                        throw new IllegalStateException(
                                "Protocol handler must be static: " + owner + '#' + methodName);
                    }
                    method = current;
                }
                return current;
            }
        }

        private static void rethrow(Throwable error) {
            if (error instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (error instanceof Error fatal) {
                throw fatal;
            }
            throw new IllegalStateException("Protocol handler failed", error);
        }
    }
}
