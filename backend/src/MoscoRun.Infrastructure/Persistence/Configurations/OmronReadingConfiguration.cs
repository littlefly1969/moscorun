using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using MoscoRun.Infrastructure.Identity;

namespace MoscoRun.Infrastructure.Persistence.Configurations;

internal sealed class OmronReadingConfiguration : IEntityTypeConfiguration<OmronReadingRow>
{
    public void Configure(EntityTypeBuilder<OmronReadingRow> builder)
    {
        builder.ToTable("omron_readings");
        builder.HasKey(x => x.Id);
        builder.Property(x => x.Id).ValueGeneratedNever();
        builder.Property(x => x.CuffKey).HasMaxLength(64).IsRequired();
        builder.Property(x => x.RecordKey).HasMaxLength(64).IsRequired();
        builder.Property(x => x.NativeHex).HasMaxLength(28).IsRequired();
        builder.HasIndex(x => new { x.OwnerId, x.MeasuredAt });
        builder.HasIndex(x => new { x.CuffKey, x.UserSlot, x.RecordKey }).IsUnique();
        builder.HasOne<AppUser>().WithMany().HasForeignKey(x => x.OwnerId).OnDelete(DeleteBehavior.Cascade);
    }
}
