package com.kinetic.network.forge;

import com.kinetic.model.domain.Hash256;
import com.kinetic.proto.network.CatalogAccess;
import com.kinetic.proto.network.CatalogCollectionOperation;
import com.kinetic.proto.network.CatalogPublication;
import com.kinetic.proto.network.CollectionOperationType;
import com.kinetic.proto.network.DefaultAnimation;
import com.kinetic.proto.network.DefaultAnimationCollectionOperation;
import com.kinetic.proto.network.GrantCollectionOperation;
import com.kinetic.proto.network.PackPresentationCollectionOperation;
import com.kinetic.proto.network.SessionFullFragment;
import com.kinetic.util.ProtoBytes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionCollectionPublicationPackingTest {
    private static final int MAX_FRAGMENT_BYTES =
            SessionCollectionPublication.FRAGMENT_BUDGET_BYTES + 256;

    @Test
    void batchesAllBuiltinAnimationsIntoOneOperation() {
        var operations = SessionCollectionPublication.packAnimations(animations(363));

        assertEquals(1, operations.size());
        assertEquals(363, operations.get(0).entries().size());
        assertTrue(operations.get(0).getSerializedSize() <= MAX_FRAGMENT_BYTES);
    }

    @Test
    void keepsAnimationOrderAndSplitsOversizedCollections() {
        var animations = animations(2_000);
        var operations = SessionCollectionPublication.packAnimations(animations);

        assertTrue(operations.size() > 1);
        var names = new ArrayList<String>();
        operations.forEach(operation -> {
            assertTrue(operation.getSerializedSize() <= MAX_FRAGMENT_BYTES,
                    "operation must stay under the fragment budget");
            operation.entries().forEach(entry -> names.add(entry.name()));
        });
        assertEquals(2_000, names.size());
        assertEquals(names.stream().sorted().toList(), names);
    }

    @Test
    void emptyCollectionsStillProduceOneExplicitFullOperation() {
        assertEquals(1, SessionCollectionPublication.packAnimations(Map.of()).size());
        assertEquals(0, SessionCollectionPublication.packAnimations(Map.of())
                .get(0).entries().size());
        assertEquals(1, SessionCollectionPublication.packGrants(List.of()).size());
        assertEquals(1, SessionCollectionPublication.packPacks(List.of()).size());
        assertEquals(1, SessionCollectionPublication.packCatalog(List.of()).size());
    }

    @Test
    void batchesGrantsAndKeepsEveryHash() {
        var grants = new ArrayList<Hash256>();
        for (var i = 0; i < 2_000; i++) {
            grants.add(hash(i));
        }
        var operations = SessionCollectionPublication.packGrants(grants);

        assertTrue(operations.size() > 1);
        var total = operations.stream().mapToInt(operation -> operation.modelIds().size()).sum();
        assertEquals(2_000, total);
        operations.forEach(operation ->
                assertTrue(operation.getSerializedSize() <= MAX_FRAGMENT_BYTES));
    }

    @Test
    void batchesCatalogRecordsAndKeepsEveryIdentity() {
        var entries = new ArrayList<CatalogPublication>();
        for (var i = 0; i < 500; i++) {
            var hash = hash(i);
            entries.add(CatalogPublication.newBuilder()
                    .setModelId(ProtoBytes.wrap(hash))
                    .setContainerId(ProtoBytes.wrap(hash))
                    .setHierarchyPath("pack/model-" + i)
                    .setAccess(CatalogAccess.CATALOG_ACCESS_PUBLIC)
                    .build());
        }
        var operations = SessionCollectionPublication.packCatalog(entries);

        assertTrue(operations.size() > 1);
        var total = operations.stream().mapToInt(operation -> operation.entries().size()).sum();
        assertEquals(500, total);
        operations.forEach(operation ->
                assertTrue(operation.getSerializedSize() <= MAX_FRAGMENT_BYTES));
    }

    @Test
    void builtinJoinPayloadFitsThreePacketsAndOneKilobyte() {
        var catalog = SessionCollectionPublication.packCatalog(List.of(
                CatalogPublication.newBuilder()
                        .setModelId(ProtoBytes.wrap(hash(1)))
                        .setContainerId(ProtoBytes.wrap(hash(2)))
                        .setHierarchyPath("misc/1_alex")
                        .setAccess(CatalogAccess.CATALOG_ACCESS_PUBLIC)
                        .build())).get(0);
        var grants = SessionCollectionPublication.packGrants(List.of()).get(0);
        var packs = SessionCollectionPublication.packPacks(List.of()).get(0);

        var total = catalog.getSerializedSize() + grants.getSerializedSize()
                + packs.getSerializedSize();
        assertTrue(total <= 1024, "builtin join payload was " + total + " bytes");
    }

    @Test
    void fullPublicationMayOmitBuiltinAnimationsAndReceiverSeedsThem() {
        var expected = Map.of("builtin:walk", hash(1));
        var receiver = new SessionCollectionPublication.Receiver(expected);
        var full = CollectionOperationType.COLLECTION_OPERATION_FULL;

        assertEquals(SessionCollectionPublication.Status.PENDING,
                receiver.acceptFull(SessionFullFragment.newBuilder()
                        .setTransferId(1).setSequence(0).setFinalFragment(false)
                        .setCatalog(CatalogCollectionOperation.newBuilder()
                                .setOpType(full).build()).build(), null).status());
        assertEquals(SessionCollectionPublication.Status.PENDING,
                receiver.acceptFull(SessionFullFragment.newBuilder()
                        .setTransferId(1).setSequence(1).setFinalFragment(false)
                        .setGrants(GrantCollectionOperation.newBuilder()
                                .setOpType(full).build()).build(), null).status());
        var result = receiver.acceptFull(SessionFullFragment.newBuilder()
                .setTransferId(1).setSequence(2).setFinalFragment(true)
                .setPackPresentations(PackPresentationCollectionOperation.newBuilder()
                        .setOpType(full).build()).build(), null);

        assertEquals(SessionCollectionPublication.Status.FULL, result.status());
        assertEquals(expected, result.publication().defaultAnimations());
    }

    @Test
    void explicitWrongBuiltinContractIsStillRejected() {
        var receiver = new SessionCollectionPublication.Receiver(Map.of("builtin:walk", hash(1)));
        var full = CollectionOperationType.COLLECTION_OPERATION_FULL;
        receiver.acceptFull(SessionFullFragment.newBuilder()
                .setTransferId(1).setSequence(0).setFinalFragment(false)
                .setCatalog(CatalogCollectionOperation.newBuilder()
                        .setOpType(full).build()).build(), null);
        receiver.acceptFull(SessionFullFragment.newBuilder()
                .setTransferId(1).setSequence(1).setFinalFragment(false)
                .setGrants(GrantCollectionOperation.newBuilder()
                        .setOpType(full).build()).build(), null);
        receiver.acceptFull(SessionFullFragment.newBuilder()
                .setTransferId(1).setSequence(2).setFinalFragment(false)
                .setPackPresentations(PackPresentationCollectionOperation.newBuilder()
                        .setOpType(full).build()).build(), null);

        var result = receiver.acceptFull(SessionFullFragment.newBuilder()
                .setTransferId(1).setSequence(3).setFinalFragment(true)
                .setDefaultAnimations(DefaultAnimationCollectionOperation.newBuilder()
                        .setOpType(full)
                        .addEntries(DefaultAnimation.newBuilder()
                                .setName("builtin:walk")
                                .setHash(ProtoBytes.wrap(hash(2)))
                                .build())
                        .build()).build(), null);
        assertEquals(SessionCollectionPublication.Status.INTRINSIC_INVALID, result.status());
    }

    private static Map<String, Hash256> animations(int count) {
        var result = new LinkedHashMap<String, Hash256>();
        for (var i = 0; i < count; i++) {
            result.put("animation:" + String.format("%04d", i), hash(i));
        }
        return result;
    }

    private static Hash256 hash(int seed) {
        var bytes = new byte[Hash256.SIZE];
        bytes[0] = (byte) (seed >>> 24);
        bytes[1] = (byte) (seed >>> 16);
        bytes[2] = (byte) (seed >>> 8);
        bytes[3] = (byte) seed;
        return new Hash256(bytes);
    }
}
