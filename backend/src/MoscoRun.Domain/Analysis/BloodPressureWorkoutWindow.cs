namespace MoscoRun.Domain.Analysis;

public sealed record BloodPressureWorkoutWindow(Guid Id, Guid OwnerId, DateTimeOffset Start, DateTimeOffset End);
