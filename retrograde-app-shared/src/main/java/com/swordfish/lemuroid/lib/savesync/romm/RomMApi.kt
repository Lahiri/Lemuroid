package com.swordfish.lemuroid.lib.savesync.romm

import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * The subset of the RomM "classic" HTTP API which is needed for saves and states sync.
 *
 * All the endpoints return raw ResponseBody: responses are decoded separately with
 * kotlinx.serialization so that we don't need to register any json converter factory.
 */
interface RomMApi {
    @GET("api/users/me")
    suspend fun getCurrentUser(): Response<ResponseBody>

    /** Exchanges a single-use pairing code created from the RomM web UI for a Client API Token. */
    @POST("api/client-tokens/exchange")
    suspend fun exchangePairCode(
        @Body payload: RequestBody,
    ): Response<ResponseBody>

    @GET("api/roms")
    suspend fun getRoms(
        @Query("limit") limit: Int,
        @Query("offset") offset: Int,
    ): Response<ResponseBody>

    @GET("api/saves")
    suspend fun getSaves(): Response<ResponseBody>

    @GET("api/states")
    suspend fun getStates(): Response<ResponseBody>

    @Multipart
    @POST("api/saves")
    suspend fun createSave(
        @Part file: MultipartBody.Part,
        @Query("rom_id") romId: Int,
        @Query("overwrite") overwrite: Boolean,
    ): Response<ResponseBody>

    @Multipart
    @POST("api/states")
    suspend fun createState(
        @Part file: MultipartBody.Part,
        @Part("emulator") emulator: RequestBody,
        @Query("rom_id") romId: Int,
        @Query("overwrite") overwrite: Boolean,
    ): Response<ResponseBody>

    @Multipart
    @PUT("api/saves/{id}")
    suspend fun updateSave(
        @Path("id") id: Int,
        @Part file: MultipartBody.Part,
        @Query("rom_id") romId: Int,
        @Query("overwrite") overwrite: Boolean,
    ): Response<ResponseBody>

    @Multipart
    @PUT("api/states/{id}")
    suspend fun updateState(
        @Path("id") id: Int,
        @Part file: MultipartBody.Part,
        @Part("emulator") emulator: RequestBody,
        @Query("rom_id") romId: Int,
        @Query("overwrite") overwrite: Boolean,
    ): Response<ResponseBody>

    @GET("api/saves/{id}/content")
    suspend fun downloadSave(
        @Path("id") id: Int,
    ): Response<ResponseBody>

    @GET("api/states/{id}/content")
    suspend fun downloadState(
        @Path("id") id: Int,
    ): Response<ResponseBody>
}
