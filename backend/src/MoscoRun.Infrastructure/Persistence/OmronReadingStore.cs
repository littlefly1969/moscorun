using Microsoft.EntityFrameworkCore;
using MoscoRun.Domain.Analysis;
using MoscoRun.Domain.Measurements;
using Npgsql;

namespace MoscoRun.Infrastructure.Persistence;

/// <summary>OMRON pressure archive. Unverified readings never enter this store; bindings are owned by authenticated athletes.</summary>
public sealed class OmronReadingStore(MoscoRunDbContext db, TimeProvider clock)
{
    private static BloodPressureContext EmptyContext => new(BloodPressurePhase.General, []);

    public async Task<OmronProfileDto> BindAsync(Guid ownerId, Guid deviceId, OmronProfileRequest request,
        CancellationToken ct = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        if (request.AssignmentId == Guid.Empty || request.UserSlot is < 1 or > 2 ||
            request.CuffKey is not { Length: 64 } || !request.CuffKey.All(IsLowerHex))
        {
            throw new ArgumentException("Identità profilo OMRON non valida.", nameof(request));
        }

        try
        {
            return await ScientificWriteGate.RunAsync(db, ownerId, async token =>
            {
                var old = await db.Set<OmronProfileRow>().AsNoTracking()
                    .SingleOrDefaultAsync(x => x.Id == request.AssignmentId, token);
                if (old is not null)
                {
                    if (old.OwnerId != ownerId || old.DeviceId != deviceId ||
                        !string.Equals(old.CuffKey, request.CuffKey, StringComparison.Ordinal) ||
                        old.UserSlot != request.UserSlot || old.ExclusiveUse != request.ExclusiveUse || old.RevokedAt != null)
                    {
                        throw new InvalidOperationException("Assegnazione OMRON non disponibile.");
                    }

                    return Profile(old);
                }

                if (await db.Set<OmronProfileRow>().AnyAsync(x => x.CuffKey == request.CuffKey &&
                        x.UserSlot == request.UserSlot && x.RevokedAt == null, token))
                {
                    throw new InvalidOperationException("Assegnazione OMRON non disponibile.");
                }

                var profile = new OmronProfileRow
                {
                    Id = request.AssignmentId,
                    OwnerId = ownerId,
                    DeviceId = deviceId,
                    CuffKey = request.CuffKey,
                    UserSlot = request.UserSlot,
                    ConfirmedAt = Normalize(clock.GetUtcNow()),
                    ExclusiveUse = request.ExclusiveUse,
                };
                db.Set<OmronProfileRow>().Add(profile);
                await db.SaveChangesAsync(token);
                return Profile(profile);
            }, ct);
        }
        catch (DbUpdateException ex) when (ex.InnerException is PostgresException { SqlState: PostgresErrorCodes.UniqueViolation })
        {
            throw new InvalidOperationException("Assegnazione OMRON non disponibile.", ex);
        }
    }

    public async Task<IReadOnlyList<OmronProfileDto>> ProfilesAsync(Guid ownerId, Guid? deviceId, CancellationToken ct = default)
    {
        var query = db.Set<OmronProfileRow>().AsNoTracking().Where(x => x.OwnerId == ownerId);
        if (deviceId is { } phone)
        {
            query = query.Where(x => x.DeviceId == phone);
        }

        var rows = await query.OrderByDescending(x => x.ConfirmedAt).ThenBy(x => x.Id).Take(100).ToListAsync(ct);
        return rows.Select(Profile).ToArray();
    }

    public Task<bool> RevokeAsync(Guid ownerId, Guid? deviceId, Guid id, CancellationToken ct = default) =>
        ScientificWriteGate.RunAsync(db, ownerId, async token =>
        {
            var profile = await db.Set<OmronProfileRow>().SingleOrDefaultAsync(x => x.OwnerId == ownerId &&
                x.Id == id && (deviceId == null || x.DeviceId == deviceId), token);
            if (profile is null)
            {
                return false;
            }

            profile.RevokedAt ??= Normalize(clock.GetUtcNow());
            await db.SaveChangesAsync(token);
            return true;
        }, ct);

    public async Task<OmronReadingDto> IngestAsync(Guid ownerId, Guid deviceId, OmronReadingRequest request,
        CancellationToken ct = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        var native = OmronNativeRecord.Decode(request.NativeHex, request.MemorySlot);
        if (native.LocalTime != request.MeasuredAt.DateTime || request.MeasuredAt > clock.GetUtcNow())
        {
            throw new ArgumentException("Orologio OMRON non verificato.", nameof(request));
        }

        try
        {
            return await ScientificWriteGate.RunAsync(db, ownerId, async token =>
            {
                var profile = await db.Set<OmronProfileRow>().AsNoTracking().SingleOrDefaultAsync(x =>
                    x.OwnerId == ownerId && x.DeviceId == deviceId && x.Id == request.AssignmentId && x.RevokedAt == null, token)
                    ?? throw new InvalidOperationException("Assegnazione OMRON non disponibile.");

                if (!request.ManuallyConfirmed && (!profile.ExclusiveUse || request.MeasuredAt <= profile.ConfirmedAt))
                {
                    throw new InvalidOperationException("Conferma individuale necessaria.");
                }

                var existing = await db.Set<OmronReadingRow>().AsNoTracking().SingleOrDefaultAsync(x =>
                    x.CuffKey == profile.CuffKey && x.UserSlot == profile.UserSlot && x.RecordKey == native.RecordKey, token);
                if (existing is not null)
                {
                    // A replay cannot transfer a reading to another owner or resurrect an exclusion.
                    if (existing.OwnerId != ownerId || existing.BindingId != profile.Id ||
                        existing.MeasuredAt != request.MeasuredAt.ToUniversalTime() ||
                        existing.OffsetMinutes != (int)request.MeasuredAt.Offset.TotalMinutes)
                    {
                        throw new InvalidOperationException("Record OMRON non disponibile.");
                    }

                    return Reading(existing, EmptyContext);
                }

                var row = CreateReading(ownerId, profile, native, request);
                db.Set<OmronReadingRow>().Add(row);
                await db.SaveChangesAsync(token);
                return Reading(row, EmptyContext);
            }, ct);
        }
        catch (DbUpdateException ex) when (ex.InnerException is PostgresException { SqlState: PostgresErrorCodes.UniqueViolation })
        {
            throw new InvalidOperationException("Record OMRON non disponibile.", ex);
        }
    }

    public Task<bool> ExcludeAsync(Guid ownerId, Guid id, CancellationToken ct = default) =>
        ScientificWriteGate.RunAsync(db, ownerId, async token =>
        {
            var row = await db.Set<OmronReadingRow>().SingleOrDefaultAsync(x => x.OwnerId == ownerId && x.Id == id, token);
            if (row is null)
            {
                return false;
            }

            row.ExcludedAt ??= Normalize(clock.GetUtcNow());
            await db.SaveChangesAsync(token);
            return true;
        }, ct);

    public async Task<OmronReadingPage> ReadAsync(Guid ownerId, DateTimeOffset asOf, DateTimeOffset from,
        DateTimeOffset to, Guid? workoutId, DateTimeOffset? beforeTime, Guid? beforeId, int limit,
        CancellationToken ct = default)
    {
        asOf = asOf.ToUniversalTime();
        from = from.ToUniversalTime();
        to = to.ToUniversalTime();
        beforeTime = beforeTime?.ToUniversalTime();
        if (asOf > clock.GetUtcNow() || from < new DateTimeOffset(2000, 1, 1, 0, 0, 0, TimeSpan.Zero) || from > to || to > asOf || limit is < 1 or > 200 ||
            beforeTime.HasValue != beforeId.HasValue)
        {
            throw new ArgumentException("Intervallo o cursore OMRON non valido.", nameof(from));
        }

        if (workoutId is { } requested)
        {
            var workout = await db.Workouts.AsNoTracking().SingleOrDefaultAsync(x =>
                x.OwnerId == ownerId && x.Id == requested && x.ReceivedAt <= asOf && x.UpdatedAt <= asOf, ct)
                ?? throw new KeyNotFoundException("Allenamento non trovato.");
            from = workout.StartedAt.AddHours(-2);
            to = new[] { workout.EndedAt.AddHours(6), asOf }.Min();
        }

        var query = db.Set<OmronReadingRow>().AsNoTracking().Where(x => x.OwnerId == ownerId &&
            x.ExcludedAt == null && x.ReceivedAt <= asOf && x.MeasuredAt >= from && x.MeasuredAt <= to);
        if (beforeTime is { } time && beforeId is { } id)
        {
            query = query.Where(x => x.MeasuredAt < time || (x.MeasuredAt == time && x.Id.CompareTo(id) < 0));
        }

        var rows = await query.OrderByDescending(x => x.MeasuredAt).ThenByDescending(x => x.Id)
            .Take(limit + 1).ToListAsync(ct);
        var selected = rows.Take(limit).ToArray();
        if (selected.Length == 0)
        {
            return new OmronReadingPage(asOf, [], false);
        }

        var start = selected.Min(x => x.MeasuredAt).AddHours(-6);
        var end = selected.Max(x => x.MeasuredAt).AddHours(2);
        // Current workout revisions only. No use in causal models until versioned workout history is available.
        var workouts = await db.Workouts.AsNoTracking().Where(x => x.OwnerId == ownerId &&
            x.ReceivedAt <= asOf && x.UpdatedAt <= asOf && x.EndedAt >= start && x.StartedAt <= end)
            .Select(x => new BloodPressureWorkoutWindow(x.Id, x.OwnerId, x.StartedAt, x.EndedAt)).ToListAsync(ct);
        var items = selected.Select(x => Reading(x, BloodPressureWorkoutAssociation.Classify(ownerId, x.MeasuredAt, workouts))).ToArray();
        return new OmronReadingPage(asOf, items, rows.Count > limit);
    }

    private OmronReadingRow CreateReading(Guid ownerId, OmronProfileRow profile, OmronNativeRecord native, OmronReadingRequest request)
    {
        return new OmronReadingRow
        {
            Id = Guid.NewGuid(),
            OwnerId = ownerId,
            BindingId = profile.Id,
            CuffKey = profile.CuffKey,
            UserSlot = profile.UserSlot,
            RecordKey = native.RecordKey,
            NativeHex = native.NativeHex,
            MemorySlot = request.MemorySlot,
            MeasuredAt = request.MeasuredAt.ToUniversalTime(),
            OffsetMinutes = (int)request.MeasuredAt.Offset.TotalMinutes,
            ReceivedAt = Normalize(clock.GetUtcNow()),
            Systolic = native.Systolic,
            Diastolic = native.Diastolic,
            Pulse = native.Pulse,
            Movement = native.Movement,
            IrregularHeartbeat = native.IrregularHeartbeat,
            ManuallyConfirmed = request.ManuallyConfirmed,
        };
    }

    private static bool IsLowerHex(char c) => c is >= '0' and <= '9' or >= 'a' and <= 'f';

    private static DateTimeOffset Normalize(DateTimeOffset time) => new(time.UtcTicks - (time.UtcTicks % 10), TimeSpan.Zero);

    private static OmronProfileDto Profile(OmronProfileRow x) => new(x.Id, x.DeviceId, x.CuffKey, x.UserSlot,
        x.ConfirmedAt, x.ExclusiveUse, x.RevokedAt);

    private static OmronReadingDto Reading(OmronReadingRow x, BloodPressureContext context) => new(x.Id, x.BindingId,
        x.UserSlot, x.MeasuredAt, x.OffsetMinutes, x.ReceivedAt, x.Systolic, x.Diastolic, x.Pulse, x.Movement,
        x.IrregularHeartbeat, x.ManuallyConfirmed, x.ExcludedAt, context);
}
