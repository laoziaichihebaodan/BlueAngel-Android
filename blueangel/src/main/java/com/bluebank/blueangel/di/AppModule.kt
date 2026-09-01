package com.bluebank.blueangel.di

import android.content.Context
import androidx.room.Room
import com.bluebank.blueangel.data.db.AppDatabase
import com.bluebank.blueangel.data.db.LogEntryDao
import com.bluebank.blueangel.data.db.SensorRecordDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "blueangel.db")
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    fun provideSensorRecordDao(db: AppDatabase): SensorRecordDao = db.sensorRecordDao()

    @Provides
    fun provideLogEntryDao(db: AppDatabase): LogEntryDao = db.logEntryDao()
}

