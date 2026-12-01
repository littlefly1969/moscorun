namespace MoscoRun.Domain.Analysis;

public sealed record BloodPressureContext(BloodPressurePhase Phase, IReadOnlyList<BloodPressureWorkoutMatch> Candidates);
