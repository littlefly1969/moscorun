namespace MoscoRun.Domain.Analysis;

public sealed record BloodPressureWorkoutMatch(Guid WorkoutId, BloodPressurePhase Phase, TimeSpan Offset);
