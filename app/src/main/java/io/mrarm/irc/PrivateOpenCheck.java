package io.mrarm.irc;

/** Cache only a reconciliation attempt, never an identity authorization. */
final class PrivateOpenCheck {
    private final Object token, observation;
    private final long generation, revision;

    PrivateOpenCheck(Object token,Object observation,long generation,long revision) {
        this.token=token;
        this.observation=observation;
        this.generation=generation;
        this.revision=revision;
    }

    boolean matches(Object current,Object currentObservation,long currentGeneration,long currentRevision) {
        return token==current && observation==currentObservation
                && generation==currentGeneration && revision==currentRevision;
    }
}
