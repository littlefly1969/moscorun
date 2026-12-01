using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;
using MoscoRun.Infrastructure.Identity;

namespace MoscoRun.Infrastructure.Persistence.Configurations;

internal sealed class OmronProfileConfiguration : IEntityTypeConfiguration<OmronProfileRow>
{
    public void Configure(EntityTypeBuilder<OmronProfileRow> builder)
    {
        builder.ToTable("omron_profiles");
        builder.HasKey(x => x.Id);
        builder.Property(x => x.Id).ValueGeneratedNever();
        builder.Property(x => x.CuffKey).HasMaxLength(64).IsRequired();
        builder.HasIndex(x => x.OwnerId);
        builder.HasIndex(x => new { x.CuffKey, x.UserSlot }).IsUnique().HasFilter("revoked_at IS NULL");
        builder.HasOne<AppUser>().WithMany().HasForeignKey(x => x.OwnerId).OnDelete(DeleteBehavior.Cascade);
    }
}
