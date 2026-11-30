package com.lockchat.app.di

import android.content.Context
import androidx.room.Room
import com.lockchat.app.data.local.AppDatabase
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
    fun provideAppDatabase(
        @ApplicationContext context: Context
    ): AppDatabase =
        Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            "lockchat.db"
        )
            .addMigrations(AppDatabase.MIGRATION_3_4)
            .fallbackToDestructiveMigration()
            .build()

    @Provides
    @Singleton
    fun provideContactoDao(db: AppDatabase) = db.contactoDao()

    @Provides
    @Singleton
    fun provideMensajeDao(db: AppDatabase) = db.mensajeDao()

    @Provides
    @Singleton
    fun provideSolicitudDao(db: AppDatabase) = db.solicitudDao()
}
