namespace MoscoRun.Domain.Analysis;

/// <summary>Temporal context only: this does not establish a causal or clinical relationship.</summary>
public enum BloodPressurePhase
{
    General,
    Before,
    During,
    ImmediateRecovery,
    EarlyRecovery,
    IntermediateRecovery,
    LateRecovery,
    Ambiguous,
}
