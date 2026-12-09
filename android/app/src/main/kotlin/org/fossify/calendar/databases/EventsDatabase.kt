package org.fossify.calendar.databases

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.fossify.calendar.R
import org.fossify.calendar.extensions.config
import org.fossify.calendar.helpers.Converters
import org.fossify.calendar.helpers.LOCAL_CALENDAR_ID
import org.fossify.calendar.interfaces.AgendaSyncDao
import org.fossify.calendar.interfaces.CalendarsDao
import org.fossify.calendar.interfaces.EventsDao
import org.fossify.calendar.interfaces.QuickTimersDao
import org.fossify.calendar.interfaces.TasksDao
import org.fossify.calendar.interfaces.WidgetsDao
import org.fossify.calendar.models.AgendaSyncEvent
import org.fossify.calendar.models.AgendaSyncTombstone
import org.fossify.calendar.models.CalendarEntity
import org.fossify.calendar.models.Event
import org.fossify.calendar.models.QuickTimer
import org.fossify.calendar.models.QuickTimerTombstone
import org.fossify.calendar.models.Task
import org.fossify.calendar.models.Widget
import org.fossify.commons.extensions.getProperPrimaryColor
import java.util.concurrent.Executors

@Database(
    entities = [
        Event::class,
        CalendarEntity::class,
        Widget::class,
        Task::class,
        AgendaSyncEvent::class,
        AgendaSyncTombstone::class,
        QuickTimer::class,
        QuickTimerTombstone::class
    ],
    version = 14
)
@TypeConverters(Converters::class)
abstract class EventsDatabase : RoomDatabase() {

    abstract fun EventsDao(): EventsDao

    abstract fun CalendarsDao(): CalendarsDao

    abstract fun WidgetsDao(): WidgetsDao

    abstract fun TasksDao(): TasksDao

    abstract fun AgendaSyncDao(): AgendaSyncDao

    abstract fun QuickTimersDao(): QuickTimersDao

    companion object {
        private var db: EventsDatabase? = null

        fun getInstance(context: Context): EventsDatabase {
            if (db == null) {
                synchronized(EventsDatabase::class) {
                    if (db == null) {
                        db = Room.databaseBuilder(
                            context = context.applicationContext,
                            klass = EventsDatabase::class.java,
                            name = "events.db"
                        )
                            .addCallback(object : Callback() {
                                override fun onCreate(db: SupportSQLiteDatabase) {
                                    super.onCreate(db)
                                    insertLocalCalendar(context)
                                }
                            })
                            .addMigrations(MIGRATION_1_2)
                            .addMigrations(MIGRATION_2_3)
                            .addMigrations(MIGRATION_3_4)
                            .addMigrations(MIGRATION_4_5)
                            .addMigrations(MIGRATION_5_6)
                            .addMigrations(MIGRATION_6_7)
                            .addMigrations(MIGRATION_7_8)
                            .addMigrations(MIGRATION_8_9)
                            .addMigrations(MIGRATION_9_10)
                            .addMigrations(MIGRATION_10_11)
                            .addMigrations(MIGRATION_11_12)
                            .addMigrations(MIGRATION_12_13)
                            .addMigrations(MIGRATION_13_14)
                            .build()
                        db!!.openHelper.setWriteAheadLoggingEnabled(true)
                    }
                }
            }
            return db!!
        }

        fun destroyInstance() {
            db = null
        }

        private fun insertLocalCalendar(context: Context) {
            Executors.newSingleThreadScheduledExecutor().execute {
                val calendar = CalendarEntity(
                    id = LOCAL_CALENDAR_ID,
                    title = context.resources.getString(R.string.regular_event),
                    color = context.getProperPrimaryColor()
                )
                db!!.CalendarsDao().insertOrUpdate(calendar)
                context.config.addDisplayCalendar(LOCAL_CALENDAR_ID.toString())
            }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL("ALTER TABLE events ADD COLUMN reminder_1_type INTEGER NOT NULL DEFAULT 0")
                    execSQL("ALTER TABLE events ADD COLUMN reminder_2_type INTEGER NOT NULL DEFAULT 0")
                    execSQL("ALTER TABLE events ADD COLUMN reminder_3_type INTEGER NOT NULL DEFAULT 0")
                    execSQL("ALTER TABLE events ADD COLUMN attendees TEXT NOT NULL DEFAULT ''")
                }
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL("ALTER TABLE events ADD COLUMN time_zone TEXT NOT NULL DEFAULT ''")
                }
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL("ALTER TABLE events ADD COLUMN availability INTEGER NOT NULL DEFAULT 0")
                }
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL("CREATE TABLE IF NOT EXISTS `widgets` (`id` INTEGER PRIMARY KEY AUTOINCREMENT, `widget_id` INTEGER NOT NULL, `period` INTEGER NOT NULL)")
                    execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_widgets_widget_id` ON `widgets` (`widget_id`)")
                }
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL("ALTER TABLE events ADD COLUMN type INTEGER NOT NULL DEFAULT 0")
                }
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL("CREATE TABLE IF NOT EXISTS `tasks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT, `task_id` INTEGER NOT NULL, `start_ts` INTEGER NOT NULL, `flags` INTEGER NOT NULL)")
                    execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tasks_id_task_id` ON `tasks` (`id`, `task_id`)")
                }
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL("ALTER TABLE event_types ADD COLUMN type INTEGER NOT NULL DEFAULT 0")
                }
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL("ALTER TABLE events ADD COLUMN status INTEGER NOT NULL DEFAULT 1")
                }
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    // remove old, invalid entries
                    execSQL("DELETE FROM `tasks` WHERE `task_id` NOT IN (SELECT e.id FROM events AS e)")
                    // SQLite doesn't support ALTER TABLE ADD CONSTRAINT, so we need to recreate the table
                    execSQL("ALTER TABLE `tasks` RENAME TO `_tasks_tmp`")
                    execSQL("DROP INDEX `index_tasks_id_task_id`")
                    execSQL("CREATE TABLE `tasks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT, `task_id` INTEGER NOT NULL, `start_ts` INTEGER NOT NULL, `flags` INTEGER NOT NULL, CONSTRAINT fk_task_id FOREIGN KEY (task_id) REFERENCES events(id) ON DELETE CASCADE)")
                    execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_tasks_id_task_id` ON `tasks` (`id`, `task_id`)")
                    execSQL("INSERT INTO `tasks` SELECT * FROM `_tasks_tmp`")
                    execSQL("DROP TABLE `_tasks_tmp`")
                }
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL("ALTER TABLE widgets ADD COLUMN header INTEGER NOT NULL DEFAULT 1")
                    execSQL("ALTER TABLE events ADD COLUMN access_level INTEGER NOT NULL DEFAULT 0")
                }
            }
        }

        /**
         * Atena Hub sync. Both tables are new and additive: the events table and
         * all existing data are left untouched.
         */
        @Suppress("MagicNumber")
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL(
                        "CREATE TABLE IF NOT EXISTS `agenda_sync_events` (" +
                            "`event_id` INTEGER NOT NULL, " +
                            "`uuid` TEXT NOT NULL, " +
                            "`synced_time` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`event_id`))"
                    )
                    execSQL(
                        "CREATE UNIQUE INDEX IF NOT EXISTS `index_agenda_sync_events_uuid` " +
                            "ON `agenda_sync_events` (`uuid`)"
                    )
                    execSQL(
                        "CREATE TABLE IF NOT EXISTS `agenda_sync_tombstones` (" +
                            "`uuid` TEXT NOT NULL, " +
                            "`deleted_at` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`uuid`))"
                    )
                }
            }
        }

        /**
         * Quick timers ("assuntos rápidos"). New tables only: events and the
         * hub sync bookkeeping are left untouched.
         */
        @Suppress("MagicNumber")
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL(
                        "CREATE TABLE IF NOT EXISTS `quick_timers` (" +
                            "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                            "`uuid` TEXT NOT NULL, " +
                            "`title` TEXT NOT NULL, " +
                            "`end_time` INTEGER NOT NULL, " +
                            "`created_time` INTEGER NOT NULL, " +
                            "`updated_time` INTEGER NOT NULL, " +
                            "`needs_sync` INTEGER NOT NULL, " +
                            "`notified` INTEGER NOT NULL)"
                    )
                    execSQL(
                        "CREATE UNIQUE INDEX IF NOT EXISTS `index_quick_timers_uuid` " +
                            "ON `quick_timers` (`uuid`)"
                    )
                    execSQL(
                        "CREATE TABLE IF NOT EXISTS `quick_timer_tombstones` (" +
                            "`uuid` TEXT NOT NULL, " +
                            "`deleted_at` INTEGER NOT NULL, " +
                            "PRIMARY KEY(`uuid`))"
                    )
                }
            }
        }

        /**
         * Deletions become durable records instead of one-shot pushes.
         *
         * `published` says the deletion is already carried by a snapshot this
         * device sent; the tombstone itself stays, so every later snapshot
         * keeps telling the other devices what was deleted. Without this, a
         * deletion was dropped after one round and the event came back.
         */
        @Suppress("MagicNumber")
        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.apply {
                    execSQL(
                        "ALTER TABLE agenda_sync_tombstones " +
                            "ADD COLUMN published INTEGER NOT NULL DEFAULT 0"
                    )
                    execSQL(
                        "ALTER TABLE quick_timer_tombstones " +
                            "ADD COLUMN published INTEGER NOT NULL DEFAULT 0"
                    )
                }
            }
        }
    }
}
