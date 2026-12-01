package com.kinetic.network.protocol;

import com.kinetic.network.frame.FrameCodec;
import com.kinetic.proto.network.ChunkFragment;
import com.kinetic.proto.network.EmitMolangSync;
import com.kinetic.proto.network.EntityAnimationActionRequest;
import com.kinetic.proto.network.ExecuteMolangEvent;
import com.kinetic.proto.network.MetadataPrefixFragment;
import com.kinetic.proto.network.MetadataPrefixRequest;
import com.kinetic.proto.network.ModelChunkRequest;
import com.kinetic.proto.network.MolangSyncEvent;
import com.kinetic.proto.network.PlayerStateReport;
import com.kinetic.proto.network.PlayerStateUpdate;
import com.kinetic.proto.network.ProjectileModelState;
import com.kinetic.proto.network.ResourceTransferCancel;
import com.kinetic.proto.network.ResourceTransferFailure;
import com.kinetic.proto.network.SelectModelRequest;
import com.kinetic.proto.network.SelectModelResult;
import com.kinetic.proto.network.ServerHello;
import com.kinetic.proto.network.SessionDeltaFragment;
import com.kinetic.proto.network.SessionFullFragment;
import com.kinetic.proto.network.SessionResponse;
import com.kinetic.proto.network.StarredModelsSnapshot;
import com.kinetic.proto.network.SubmitRouletteExpressionRequest;
import com.kinetic.proto.network.SwingHandRequest;
import com.kinetic.proto.network.UpdateStarredModelRequest;
import com.kinetic.proto.network.VehicleModelState;
import us.hebi.quickbuf.ProtoMessage;

/** Stable ids and the only parser/handler registry for the current wire. */
public final class ProtocolMessages {
    public static final int SERVER_HELLO_ID = 0;
    public static final int SESSION_RESPONSE_ID = 1;
    public static final int SESSION_FULL_FRAGMENT_ID = 2;
    public static final int SESSION_DELTA_FRAGMENT_ID = 3;
    public static final int METADATA_PREFIX_REQUEST_ID = 4;
    public static final int MODEL_CHUNK_REQUEST_ID = 5;
    /** Reserved for the retired presentation protocol; not registered on the wire. */
    public static final int PRESENTATION_PAGE_REQUEST_ID = 6;
    public static final int RESOURCE_TRANSFER_CANCEL_ID = 7;
    public static final int RESOURCE_TRANSFER_FAILURE_ID = 8;
    public static final int SELECT_MODEL_REQUEST_ID = 9;
    public static final int SELECT_MODEL_RESULT_ID = 10;
    public static final int METADATA_PREFIX_FRAGMENT_ID = 11;
    public static final int CHUNK_FRAGMENT_ID = 12;

    /** Reserved for the retired presentation protocol; not registered on the wire. */
    public static final int PREVIEW_FRAGMENT_ID = 13;
    public static final int ICON_FRAGMENT_ID = 14;
    public static final int PACK_COVER_FRAGMENT_ID = 15;

    public static final int PLAYER_STATE_REPORT_ID = 16;
    public static final int PLAYER_STATE_UPDATE_ID = 17;
    public static final int STARRED_MODELS_SNAPSHOT_ID = 18;
    public static final int UPDATE_STARRED_MODEL_REQUEST_ID = 19;
    public static final int ENTITY_ANIMATION_ACTION_REQUEST_ID = 20;
    public static final int EXECUTE_MOLANG_EVENT_ID = 21;
    public static final int SUBMIT_ROULETTE_EXPRESSION_REQUEST_ID = 22;
    public static final int EMIT_MOLANG_SYNC_ID = 23;
    public static final int MOLANG_SYNC_EVENT_ID = 24;
    public static final int SWING_HAND_REQUEST_ID = 25;
    public static final int PROJECTILE_MODEL_STATE_ID = 26;
    public static final int VEHICLE_MODEL_STATE_ID = 27;

    // Handler lambdas defer mixed-side target-class resolution until direction validation;
    // direct method references make the JVM resolve client-only types on dedicated servers.
    public static final ProtocolMessageRegistry REGISTRY = ProtocolMessageRegistry.builder()
            .add(spec(SERVER_HELLO_ID, MessageDirection.SERVER_TO_CLIENT,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    ServerHello.class, ServerHello::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.ClientSessionProtocolHandler", "handleServerHello")))
            .add(spec(SESSION_RESPONSE_ID, MessageDirection.CLIENT_TO_SERVER,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    SessionResponse.class, SessionResponse::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.SessionProtocolHandler", "handleSessionResponse")))
            .add(spec(SESSION_FULL_FRAGMENT_ID, MessageDirection.SERVER_TO_CLIENT,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    SessionFullFragment.class, SessionFullFragment::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.ClientSessionProtocolHandler", "handleSessionFullFragment")))
            .add(spec(SESSION_DELTA_FRAGMENT_ID, MessageDirection.SERVER_TO_CLIENT,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    SessionDeltaFragment.class, SessionDeltaFragment::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.ClientSessionProtocolHandler", "handleSessionDeltaFragment")))
            .add(spec(METADATA_PREFIX_REQUEST_ID, MessageDirection.CLIENT_TO_SERVER,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    MetadataPrefixRequest.class, MetadataPrefixRequest::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.SessionProtocolHandler", "handleMetadataPrefixRequest")))
            .add(spec(MODEL_CHUNK_REQUEST_ID, MessageDirection.CLIENT_TO_SERVER,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    ModelChunkRequest.class, ModelChunkRequest::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.SessionProtocolHandler", "handleModelChunkRequest")))
            .add(spec(RESOURCE_TRANSFER_CANCEL_ID, MessageDirection.CLIENT_TO_SERVER,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    ResourceTransferCancel.class, ResourceTransferCancel::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.SessionProtocolHandler", "handleResourceTransferCancel")))
            .add(spec(RESOURCE_TRANSFER_FAILURE_ID, MessageDirection.SERVER_TO_CLIENT,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    ResourceTransferFailure.class, ResourceTransferFailure::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.ClientSessionProtocolHandler", "handleResourceTransferFailure")))
            .add(spec(SELECT_MODEL_REQUEST_ID, MessageDirection.CLIENT_TO_SERVER,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    SelectModelRequest.class, SelectModelRequest::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.SessionProtocolHandler", "handleSelectModelRequest")))
            .add(spec(SELECT_MODEL_RESULT_ID, MessageDirection.SERVER_TO_CLIENT,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    SelectModelResult.class, SelectModelResult::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.ClientSessionProtocolHandler", "handleSelectModelResult")))
            .add(spec(METADATA_PREFIX_FRAGMENT_ID, MessageDirection.SERVER_TO_CLIENT,
                    ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN,
                    MetadataPrefixFragment.class, MetadataPrefixFragment::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.ClientSessionProtocolHandler", "handleMetadataPrefixFragment")))
            .add(spec(CHUNK_FRAGMENT_ID, MessageDirection.SERVER_TO_CLIENT,
                    ProtocolMessageSpec.AttachmentPolicy.REQUIRED,
                    ChunkFragment.class, ChunkFragment::parseFrom,
                    ProtocolHandlers.deferred("com.kinetic.network.forge.ClientSessionProtocolHandler", "handleChunkFragment")))
            .add(proto(PLAYER_STATE_REPORT_ID, MessageDirection.CLIENT_TO_SERVER,
                    PlayerStateReport.class, ProtocolLimits.MAX_PLAYER_STATE_BYTES,
                    PlayerStateReport::parseFrom,
                    ProtocolHandlers.deferredMessage("com.kinetic.network.forge.PlayerStateHandler", "handleReport")))
            .add(proto(PLAYER_STATE_UPDATE_ID, MessageDirection.SERVER_TO_CLIENT,
                    PlayerStateUpdate.class, ProtocolLimits.MAX_PLAYER_STATE_BYTES,
                    PlayerStateUpdate::parseFrom,
                    ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ClientPlayerStateHandler", "handleUpdate")))
            .add(proto(STARRED_MODELS_SNAPSHOT_ID, MessageDirection.SERVER_TO_CLIENT,
                    StarredModelsSnapshot.class, ProtocolLimits.MAX_MODEL_SET_BYTES,
                    StarredModelsSnapshot::parseFrom,
                    ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ClientControlHandler", "handleStarredModels")))
            .add(proto(UPDATE_STARRED_MODEL_REQUEST_ID, MessageDirection.CLIENT_TO_SERVER,
                    UpdateStarredModelRequest.class, ProtocolLimits.MAX_STAR_UPDATE_BYTES,
                    UpdateStarredModelRequest::parseFrom,
                    ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ControlHandler", "handleUpdateStar")))
            .add(proto(ENTITY_ANIMATION_ACTION_REQUEST_ID, MessageDirection.CLIENT_TO_SERVER,
                    EntityAnimationActionRequest.class, ProtocolLimits.MAX_ENTITY_ACTION_BYTES,
                    EntityAnimationActionRequest::parseFrom,
                    ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ControlHandler", "handleEntityAnimation")))
            .add(proto(EXECUTE_MOLANG_EVENT_ID, MessageDirection.SERVER_TO_CLIENT,
                    ExecuteMolangEvent.class, ProtocolLimits.MAX_MOLANG_EVENT_BYTES,
                    ExecuteMolangEvent::parseFrom, ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ClientControlHandler", "handleExecuteMolang")))
            .add(proto(SUBMIT_ROULETTE_EXPRESSION_REQUEST_ID, MessageDirection.CLIENT_TO_SERVER,
                    SubmitRouletteExpressionRequest.class, ProtocolLimits.MAX_ENTITY_ACTION_BYTES,
                    SubmitRouletteExpressionRequest::parseFrom, ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ControlHandler", "handleSubmitRoulette")))
            .add(proto(EMIT_MOLANG_SYNC_ID, MessageDirection.CLIENT_TO_SERVER,
                    EmitMolangSync.class, ProtocolLimits.MAX_STAR_UPDATE_BYTES,
                    EmitMolangSync::parseFrom,
                    ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ControlHandler", "handleEmitMolangSync")))
            .add(proto(MOLANG_SYNC_EVENT_ID, MessageDirection.SERVER_TO_CLIENT,
                    MolangSyncEvent.class, ProtocolLimits.MAX_MOLANG_SYNC_BYTES,
                    MolangSyncEvent::parseFrom,
                    ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ClientControlHandler", "handleMolangSync")))
            .add(proto(SWING_HAND_REQUEST_ID, MessageDirection.CLIENT_TO_SERVER,
                    SwingHandRequest.class, ProtocolLimits.MAX_SWING_HAND_BYTES,
                    SwingHandRequest::parseFrom,
                    ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ControlHandler", "handleSwingHand")))
            .add(proto(PROJECTILE_MODEL_STATE_ID, MessageDirection.SERVER_TO_CLIENT,
                    ProjectileModelState.class, ProtocolLimits.MAX_MINECRAFT_STATE_BYTES,
                    ProjectileModelState::parseFrom,
                    ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ClientMinecraftStateHandler", "handleProjectile")))
            .add(proto(VEHICLE_MODEL_STATE_ID, MessageDirection.SERVER_TO_CLIENT,
                    VehicleModelState.class, ProtocolLimits.MAX_MINECRAFT_STATE_BYTES,
                    VehicleModelState::parseFrom,
                    ProtocolHandlers.deferredMessage("com.kinetic.network.forge.ClientMinecraftStateHandler", "handleVehicle")))
            .build();

    private ProtocolMessages() {
    }

    private static <T extends ProtoMessage<T>> ProtocolMessageSpec<T> spec(
            int id, MessageDirection direction,
            ProtocolMessageSpec.AttachmentPolicy attachmentPolicy, Class<T> type,
            ProtocolMessageSpec.Parser<T> parser, ProtocolMessageSpec.Handler<T> handler) {
        return new ProtocolMessageSpec<>(id, direction, type,
                FrameCodec.MAX_DECODED_PROTO_BYTES, attachmentPolicy, parser, handler);
    }

    private static <T extends ProtoMessage<T>> ProtocolMessageSpec<T> proto(
            int id, MessageDirection direction, Class<T> type, int maxBytes,
            ProtocolMessageSpec.Parser<T> parser,
            ProtocolMessageSpec.Handler<T> handler) {
        return new ProtocolMessageSpec<>(id, direction, type, maxBytes,
                ProtocolMessageSpec.AttachmentPolicy.FORBIDDEN, parser, handler);
    }
}
