package io.mrarm.irc;

import java.util.ArrayList;
import java.util.List;

/** Cache only a reconciliation attempt, never an identity authorization. */
final class PrivateOpenCheck {
    private final Object token, observation;
    private final long generation, revision;
    private final List<String> candidates;

    PrivateOpenCheck(Object token,Object observation,long generation,long revision,List<String> candidates) {
        this.token=token;
        this.observation=observation;
        this.generation=generation;
        this.revision=revision;
        this.candidates=new ArrayList<>(candidates);
    }

    boolean matches(Object current,Object currentObservation,long currentGeneration,long currentRevision,
                    List<String> currentCandidates) {
        return token==current && observation==currentObservation
                && generation==currentGeneration && revision==currentRevision
                && candidates.equals(currentCandidates);
    }
}
