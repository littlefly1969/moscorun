namespace MoscoRun.Infrastructure.Persistence;

public sealed record OmronReadingRequest(Guid AssignmentId, int MemorySlot, string NativeHex,
    DateTimeOffset MeasuredAt, bool ManuallyConfirmed);
