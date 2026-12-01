using MoscoRun.Domain.Analysis;

namespace MoscoRun.Infrastructure.Persistence;

public sealed class OmronAnalysisReader(MoscoRunDbContext db, TimeProvider clock)
{
    public async Task<BloodPressureReport> ReadAsync(Guid ownerId, DateTimeOffset asOf, DateTimeOffset from,
        DateTimeOffset to, Guid? workoutId, CancellationToken ct = default)
    {
        if (from > to || to > asOf || to - from > TimeSpan.FromDays(366))
        {
            throw new ArgumentException("Intervallo di analisi OMRON non valido.", nameof(from));
        }

        var store = new OmronReadingStore(db, clock);
        var readings = new List<BloodPressureSample>();
        DateTimeOffset? beforeTime = null;
        Guid? beforeId = null;
        while (true)
        {
            var page = await store.ReadAsync(ownerId, asOf, from, to, workoutId, beforeTime, beforeId, 200, ct);
            readings.AddRange(page.Items.Select(x => new BloodPressureSample(x.Id, x.MeasuredAt, x.Systolic, x.Diastolic,
                x.Pulse, x.Movement, x.IrregularHeartbeat, x.Context)));
            if (!page.HasMore)
            {
                break;
            }

            if (readings.Count >= 10000)
            {
                throw new ArgumentException("Ridurre l'intervallo di analisi OMRON.", nameof(from));
            }

            var last = page.Items[^1];
            beforeTime = last.MeasuredAt;
            beforeId = last.Id;
        }

        // A workout query has its own temporal range; exclude other candidate sessions from the paired report.
        if (workoutId is { } id)
        {
            readings = readings.Where(x => x.Context.Candidates.Any(c => c.WorkoutId == id)).ToList();
            if (readings.Count > 0)
            {
                from = readings.Min(x => x.Time);
                to = readings.Max(x => x.Time);
            }
        }

        var report = BloodPressureAnalysis.Analyze(asOf, from, to, readings);
        return workoutId is { } workout
            ? report with { RecoveryPairs = report.RecoveryPairs.Where(x => x.WorkoutId == workout).ToArray() }
            : report;
    }
}
