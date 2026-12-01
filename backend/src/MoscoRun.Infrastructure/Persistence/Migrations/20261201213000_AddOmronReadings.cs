using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace MoscoRun.Infrastructure.Persistence.Migrations
{
    public partial class AddOmronReadings : Migration
    {
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "omron_profiles",
                schema: "moscorun",
                columns: table => new
                {
                    id = table.Column<Guid>(type: "uuid", nullable: false),
                    owner_id = table.Column<Guid>(type: "uuid", nullable: false),
                    device_id = table.Column<Guid>(type: "uuid", nullable: false),
                    cuff_key = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: false),
                    user_slot = table.Column<int>(type: "integer", nullable: false),
                    confirmed_at = table.Column<DateTimeOffset>(type: "timestamp with time zone", nullable: false),
                    exclusive_use = table.Column<bool>(type: "boolean", nullable: false),
                    revoked_at = table.Column<DateTimeOffset>(type: "timestamp with time zone", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("pk_omron_profiles", x => x.id);
                    table.ForeignKey(
                        name: "fk_omron_profiles_asp_net_users_owner_id",
                        column: x => x.owner_id,
                        principalSchema: "moscorun",
                        principalTable: "AspNetUsers",
                        principalColumn: "id",
                        onDelete: ReferentialAction.Cascade);
                });

            migrationBuilder.CreateIndex(
                name: "ix_omron_profiles_owner_id",
                schema: "moscorun",
                table: "omron_profiles",
                column: "owner_id");

            migrationBuilder.CreateIndex(
                name: "ix_omron_profiles_cuff_key_user_slot",
                schema: "moscorun",
                table: "omron_profiles",
                columns: new[] { "cuff_key", "user_slot" },
                unique: true,
                filter: "revoked_at IS NULL");

            migrationBuilder.CreateTable(
                name: "omron_readings",
                schema: "moscorun",
                columns: table => new
                {
                    id = table.Column<Guid>(type: "uuid", nullable: false),
                    owner_id = table.Column<Guid>(type: "uuid", nullable: false),
                    binding_id = table.Column<Guid>(type: "uuid", nullable: false),
                    cuff_key = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: false),
                    user_slot = table.Column<int>(type: "integer", nullable: false),
                    record_key = table.Column<string>(type: "character varying(64)", maxLength: 64, nullable: false),
                    native_hex = table.Column<string>(type: "character varying(28)", maxLength: 28, nullable: false),
                    memory_slot = table.Column<int>(type: "integer", nullable: false),
                    measured_at = table.Column<DateTimeOffset>(type: "timestamp with time zone", nullable: false),
                    offset_minutes = table.Column<int>(type: "integer", nullable: false),
                    received_at = table.Column<DateTimeOffset>(type: "timestamp with time zone", nullable: false),
                    systolic = table.Column<int>(type: "integer", nullable: false),
                    diastolic = table.Column<int>(type: "integer", nullable: false),
                    pulse = table.Column<int>(type: "integer", nullable: false),
                    movement = table.Column<bool>(type: "boolean", nullable: false),
                    irregular_heartbeat = table.Column<bool>(type: "boolean", nullable: false),
                    manually_confirmed = table.Column<bool>(type: "boolean", nullable: false),
                    excluded_at = table.Column<DateTimeOffset>(type: "timestamp with time zone", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("pk_omron_readings", x => x.id);
                    table.ForeignKey(
                        name: "fk_omron_readings_asp_net_users_owner_id",
                        column: x => x.owner_id,
                        principalSchema: "moscorun",
                        principalTable: "AspNetUsers",
                        principalColumn: "id",
                        onDelete: ReferentialAction.Cascade);
                });

            migrationBuilder.CreateIndex(
                name: "ix_omron_readings_owner_id_measured_at",
                schema: "moscorun",
                table: "omron_readings",
                columns: new[] { "owner_id", "measured_at" });

            migrationBuilder.CreateIndex(
                name: "ix_omron_readings_cuff_key_user_slot_record_key",
                schema: "moscorun",
                table: "omron_readings",
                columns: new[] { "cuff_key", "user_slot", "record_key" },
                unique: true);
        }

        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(name: "omron_readings", schema: "moscorun");
            migrationBuilder.DropTable(name: "omron_profiles", schema: "moscorun");
        }
    }
}
