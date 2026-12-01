namespace MoscoRun.Domain.Analysis;

public sealed record BloodPressureRecoveryPair(Guid WorkoutId, Guid BeforeId, Guid AfterId, BloodPressurePhase Phase,
    double MinutesBefore, double MinutesAfter, int DeltaSystolic, int DeltaDiastolic, int DeltaPulse);
