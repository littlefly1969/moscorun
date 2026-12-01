using System.Security.Cryptography;

namespace MoscoRun.Domain.Measurements;

/// <summary>Independent validation of the native HEM-7322T record before scientific storage.</summary>
public sealed record OmronNativeRecord(DateTime LocalTime, int Systolic, int Diastolic, int Pulse,
    bool Movement, bool IrregularHeartbeat, string RecordKey, string NativeHex)
{
    public static OmronNativeRecord Decode(string nativeHex, int memorySlot)
    {
        ArgumentNullException.ThrowIfNull(nativeHex);
        if (nativeHex.Length != 28 || memorySlot is < 0 or >= 100)
        {
            throw new ArgumentException("Record OMRON non valido.", nameof(nativeHex));
        }

        byte[] raw;
        try
        {
            raw = Convert.FromHexString(nativeHex);
        }
        catch (FormatException ex)
        {
            throw new ArgumentException("Record OMRON non valido.", nameof(nativeHex), ex);
        }

        var systolic = raw[1] + 25;
        var diastolic = (int)raw[0];
        var pulse = (int)raw[3];
        if (raw.All(x => x == 255) || diastolic == 0 || systolic <= diastolic || pulse == 0)
        {
            throw new ArgumentException("Valori OMRON non validi.", nameof(nativeHex));
        }

        var local = new DateTime(2000 + raw[2], (raw[4] >> 2) & 15, ((raw[4] & 3) << 3) | (raw[5] >> 5),
            raw[5] & 31, ((raw[6] & 15) << 2) | (raw[7] >> 6), raw[7] & 63, DateTimeKind.Unspecified);
        var identity = new byte[raw.Length + 1];
        identity[0] = (byte)memorySlot;
        raw.CopyTo(identity, 1);
        return new OmronNativeRecord(local, systolic, diastolic, pulse, (raw[4] & 128) != 0,
            (raw[4] & 64) != 0, Convert.ToHexStringLower(SHA256.HashData(identity)), Convert.ToHexStringLower(raw));
    }
}
