namespace MoscoRun.Infrastructure.Persistence;

public sealed record OmronProfileRequest(Guid AssignmentId, string CuffKey, int UserSlot, bool ExclusiveUse);
