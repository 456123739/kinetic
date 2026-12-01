package com.kinetic.model.session.client.state;

import com.kinetic.model.catalog.snapshot.CatalogRecord;
import com.kinetic.model.catalog.snapshot.CatalogSnapshot;
import com.kinetic.model.domain.Hash256;
import com.kinetic.model.domain.ModelScanReport;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable Pending/Ready/Failed state for one publication owner. */
public final class ActivationSnapshot {
    private final RemotePublicationSnapshot publication;
    private final Map<Hash256, State> entries;

    public ActivationSnapshot(RemotePublicationSnapshot publication,
                              Map<Hash256, State> entries) {
        this.publication = Objects.requireNonNull(publication, "publication");
        Objects.requireNonNull(entries, "entries");
        if (!publication.entries().keySet().equals(entries.keySet())) {
            throw new IllegalArgumentException(
                    "Activation entries do not match publication authority");
        }
        var copy = new LinkedHashMap<Hash256, State>();
        publication.entries().forEach((modelId, expected) -> {
            var state = Objects.requireNonNull(entries.get(modelId), "state");
            if (!expected.equals(state.publication())) {
                throw new IllegalArgumentException(
                        "Activation state does not match publication entry");
            }
            if (state instanceof Ready ready) {
                var record = ready.record();
                if (!modelId.equals(record.entry().modelId())
                        || !expected.path().equals(record.entry().path())
                        || expected.access() != record.entry().access()) {
                    throw new IllegalArgumentException(
                            "Ready record does not match publication authority");
                }
            }
            copy.put(modelId, state);
        });
        this.entries = Collections.unmodifiableMap(copy);
    }

    public static ActivationSnapshot pending(RemotePublicationSnapshot publication) {
        var states = new LinkedHashMap<Hash256, State>();
        publication.entries().forEach((modelId, entry) ->
                states.put(modelId, new Pending(entry)));
        return new ActivationSnapshot(publication, states);
    }

    /** Keeps every entry except {@code activateNow} deferred until an explicit demand. */
    public static ActivationSnapshot deferred(RemotePublicationSnapshot publication,
                                              java.util.Set<Hash256> activateNow) {
        Objects.requireNonNull(publication, "publication");
        Objects.requireNonNull(activateNow, "activateNow");
        if (!publication.entries().keySet().containsAll(activateNow)) {
            throw new IllegalArgumentException("Activation set references an unknown entry");
        }
        var states = new LinkedHashMap<Hash256, State>();
        publication.entries().forEach((modelId, entry) -> states.put(modelId,
                activateNow.contains(modelId) ? new Pending(entry) : new Deferred(entry)));
        return new ActivationSnapshot(publication, states);
    }

    public RemotePublicationSnapshot publication() {
        return publication;
    }

    public Map<Hash256, State> entries() {
        return entries;
    }

    public boolean terminal() {
        return entries.values().stream().noneMatch(Pending.class::isInstance);
    }

    public CatalogSnapshot readyCatalog() {
        var records = new LinkedHashMap<Hash256, CatalogRecord>();
        entries.forEach((modelId, state) -> {
            if (state instanceof Ready ready) {
                records.put(modelId, ready.record());
            }
        });
        return new CatalogSnapshot(records, publication.packs(), ModelScanReport.empty());
    }

    public List<Failed> failures() {
        return entries.values().stream().filter(Failed.class::isInstance)
                .map(Failed.class::cast).toList();
    }

    public sealed interface State permits Pending, Deferred, Ready, Failed {
        PublicationEntry publication();
    }

    public record Pending(PublicationEntry publication) implements State {
        public Pending {
            Objects.requireNonNull(publication, "publication");
        }
    }

    /** Known to the server catalog, but no local/remote activation has been requested yet. */
    public record Deferred(PublicationEntry publication) implements State {
        public Deferred {
            Objects.requireNonNull(publication, "publication");
        }
    }

    public record Ready(PublicationEntry publication, CatalogRecord record) implements State {
        public Ready {
            Objects.requireNonNull(publication, "publication");
            Objects.requireNonNull(record, "record");
        }
    }

    public record Failed(PublicationEntry publication,
                         ActivationFailure failure) implements State {
        public Failed {
            Objects.requireNonNull(publication, "publication");
            Objects.requireNonNull(failure, "failure");
        }
    }
}
