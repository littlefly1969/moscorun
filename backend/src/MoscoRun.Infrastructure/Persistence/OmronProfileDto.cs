namespace MoscoRun.Infrastructure.Persistence;

public sealed record OmronProfileDto(Guid Id, Guid DeviceId, string CuffKey, int UserSlot, DateTimeOffset ConfirmedAt,
    bool ExclusiveUse, DateTimeOffset? RevokedAt);
