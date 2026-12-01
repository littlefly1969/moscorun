namespace MoscoRun.Domain.Analysis;

/// <summary>Pure projection from a measurement and the current workout history. Recompute after late imports.</summary>
public static class BloodPressureWorkoutAssociation
{
    public static BloodPressureContext Classify(Guid ownerId, DateTimeOffset measuredAt,
        IEnumerable<BloodPressureWorkoutWindow> workouts)
    {
        var candidates = workouts
            .Where(w => w.OwnerId == ownerId && w.End > w.Start)
            .Select(w => Match(measuredAt, w))
            .OfType<BloodPressureWorkoutMatch>()
            .Distinct()
            .OrderBy(w => w.Offset.Duration())
            .ThenBy(w => w.WorkoutId)
            .ToArray();

        return new BloodPressureContext(candidates.Length switch
        {
            0 => BloodPressurePhase.General,
            1 => candidates[0].Phase,
            _ => BloodPressurePhase.Ambiguous,
        }, candidates);
    }

    private static BloodPressureWorkoutMatch? Match(DateTimeOffset time, BloodPressureWorkoutWindow workout)
    {
        if (time < workout.Start)
        {
            var offset = time - workout.Start;
            return offset >= TimeSpan.FromHours(-2)
                ? new(workout.Id, BloodPressurePhase.Before, offset)
                : null;
        }

        if (time < workout.End)
        {
            return new(workout.Id, BloodPressurePhase.During, time - workout.Start);
        }

        var after = time - workout.End;
        var phase = after.TotalMinutes switch
        {
            < 15 => BloodPressurePhase.ImmediateRecovery,
            < 60 => BloodPressurePhase.EarlyRecovery,
            < 180 => BloodPressurePhase.IntermediateRecovery,
            <= 360 => BloodPressurePhase.LateRecovery,
            _ => BloodPressurePhase.General,
        };
        return phase == BloodPressurePhase.General ? null : new(workout.Id, phase, after);
    }
}
