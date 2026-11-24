package com.bluebank.blueangel.di

import android.content.Context
import androidx.room.Room
import com.bluebank.blueangel.data.db.AppDatabase
import com.bluebank.blueangel.data.db.FcbRecordDao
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
            // Versions 1-2 only held legacy SEL data that no longer applies.
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    fun provideFcbRecordDao(db: AppDatabase): FcbRecordDao = db.fcbRecordDao()
}
