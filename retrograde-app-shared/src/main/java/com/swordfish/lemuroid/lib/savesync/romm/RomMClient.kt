package com.swordfish.lemuroid.lib.savesync.romm

import com.swordfish.lemuroid.common.kotlin.writeBytesAtomic
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import timber.log.Timber
import java.io.File
import java.util.concurrent.TimeUnit

/** Thin wrapper around the RomM HTTP API, decoding json payloads with kotlinx.serialization. */
class RomMClient(serverUrl: String, apiToken: String) {
    private val json = Json { ignoreUnknownKeys = true }

    private val okHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(AuthInterceptor(apiToken))
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()

    private val api =
        Retrofit.Builder()
            .baseUrl(serverUrl)
            .client(okHttpClient)
            .build()
            .create(RomMApi::class.java)

    /** Returns null if the connection succeeds, or a human readable error message. */
    suspend fun testConnection(): String? =
        try {
            val response = api.getCurrentUser()
            when {
                response.isSuccessful -> null
                response.code() == 401 || response.code() == 403 -> "The server rejected the API token."
                else -> "The server responded with error code ${response.code()}."
            }
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }

    /** Exchanges a single-use pairing code created from the RomM web UI for a Client API Token. */
    suspend fun exchangePairCode(pairCode: String): String {
        // The server ignores dashes and letter case, and the code is only digits, so the
        // interpolated json body is safe.
        val normalizedCode = pairCode.replace("-", "").trim().uppercase()
        val payload = """{"code":"$normalizedCode"}""".toRequestBody("application/json".toMediaType())
        val response = execute { api.exchangePairCode(payload) }
        val body = response.body()?.string().orEmpty()
        val rawToken =
            runCatching { json.decodeFromString(RomMPairExchangeResponse.serializer(), body).rawToken }
                .getOrElse { throw RomMException("Failed to decode pairing response: ${it.message}") }
        if (!rawToken.startsWith("rmm_")) {
            throw RomMException("The server returned a token in an unexpected format")
        }
        return rawToken
    }

    /** Fetches all the ROMs of the current user, handling paginated responses. */
    suspend fun getAllRoms(): List<RomMRom> {
        val roms = mutableListOf<RomMRom>()
        var offset = 0
        while (true) {
            val response = execute { api.getRoms(PAGE_SIZE, offset) }
            val page = decode(response, RomMRomsPage.serializer(), "roms")
            roms.addAll(page.items)
            offset += page.items.size
            if (page.items.isEmpty() || offset >= page.total) break
        }
        return roms
    }

    suspend fun getAllSaves(): List<RomMAsset> =
        decode(execute { api.getSaves() }, listSerializer(RomMAsset.serializer()), "saves")

    suspend fun getAllStates(): List<RomMAsset> =
        decode(execute { api.getStates() }, listSerializer(RomMAsset.serializer()), "states")

    suspend fun uploadSave(
        localFile: File,
        remoteFileName: String,
        emulator: String?,
        romId: Int,
    ): RomMAsset =
        decodeAsset(
            execute { api.createSave(createFilePart(localFile, remoteFileName, SAVE_FILE_FIELD), romId, true) },
            remoteFileName,
            isState = false,
        )

    suspend fun uploadState(
        localFile: File,
        remoteFileName: String,
        emulator: String?,
        romId: Int,
    ): RomMAsset =
        decodeAsset(
            execute {
                api.createState(
                    createFilePart(localFile, remoteFileName, STATE_FILE_FIELD),
                    createEmulatorPart(emulator),
                    romId,
                    true,
                )
            },
            remoteFileName,
            isState = true,
        )

    suspend fun updateSave(
        assetId: Int,
        localFile: File,
        remoteFileName: String,
        emulator: String?,
        romId: Int,
    ): RomMAsset =
        decodeAsset(
            execute {
                api.updateSave(
                    assetId,
                    createFilePart(localFile, remoteFileName, SAVE_FILE_FIELD),
                    romId,
                    true,
                )
            },
            remoteFileName,
            isState = false,
        )

    suspend fun updateState(
        assetId: Int,
        localFile: File,
        remoteFileName: String,
        emulator: String?,
        romId: Int,
    ): RomMAsset =
        decodeAsset(
            execute {
                api.updateState(
                    assetId,
                    createFilePart(localFile, remoteFileName, STATE_FILE_FIELD),
                    createEmulatorPart(emulator),
                    romId,
                    true,
                )
            },
            remoteFileName,
            isState = true,
        )

    /** Downloads the content of a save or state into localFile. */
    suspend fun downloadAsset(
        asset: RomMAsset,
        isState: Boolean,
        localFile: File,
    ) {
        val response = execute { if (isState) api.downloadState(asset.id) else api.downloadSave(asset.id) }
        localFile.parentFile?.mkdirs()
        response.body()?.byteStream()?.use { inputStream ->
            localFile.writeBytesAtomic(inputStream.readBytes())
        } ?: throw RomMException("Empty response body while downloading ${asset.fileName}")
    }

    private suspend fun execute(request: suspend () -> Response<ResponseBody>): Response<ResponseBody> {
        val response = request()
        if (!response.isSuccessful) {
            val errorBody = runCatching { response.errorBody()?.string()?.take(500) }.getOrNull().orEmpty()
            throw RomMException("RomM request failed with code ${response.code()}: $errorBody", response.code())
        }
        return response
    }

    private fun createFilePart(
        localFile: File,
        remoteFileName: String,
        fieldName: String,
    ): MultipartBody.Part {
        val requestBody: RequestBody = localFile.asRequestBody("application/octet-stream".toMediaType())
        return MultipartBody.Part.createFormData(fieldName, remoteFileName, requestBody)
    }

    private fun createEmulatorPart(emulator: String?): RequestBody {
        return requireNotNull(emulator) { "States must always specify the emulator" }
            .toRequestBody("text/plain".toMediaType())
    }

    /** Some RomM versions return a list when multiple parts are uploaded; we always upload a single file. */
    private suspend fun decodeAsset(
        response: Response<ResponseBody>,
        remoteFileName: String,
        isState: Boolean,
    ): RomMAsset {
        val body = response.body()?.string()
        return try {
            json.decodeFromString(RomMAsset.serializer(), body ?: "")
        } catch (e: Exception) {
            // Fallback: refetch the whole list and find the asset we just uploaded by name.
            val assets =
                try {
                    if (isState) getAllStates() else getAllSaves()
                } catch (ignored: Exception) {
                    throw RomMException("Failed to decode upload response: ${e.message}")
                }
            assets.filter { it.fileName == remoteFileName }
                .maxByOrNull { it.updatedAt ?: "" }
                ?: throw RomMException("Failed to decode upload response: ${e.message}")
        }
    }

    private fun <T> decode(
        response: Response<ResponseBody>,
        serializer: KSerializer<T>,
        context: String,
    ): T {
        val body = response.body()?.string()
        return try {
            json.decodeFromString(serializer, body ?: "")
        } catch (e: Exception) {
            throw RomMException("Failed to decode $context response: ${e.message}")
        }
    }

    private fun <T> listSerializer(serializer: KSerializer<T>) = ListSerializer(serializer)

    companion object {
        private const val PAGE_SIZE = 500
        private const val SAVE_FILE_FIELD = "saveFile"
        private const val STATE_FILE_FIELD = "stateFile"
    }

    private class AuthInterceptor(private val apiToken: String) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
            val request =
                chain.request().newBuilder().apply {
                    // The token is empty while pairing, which does not require authentication.
                    if (apiToken.isNotEmpty()) header("Authorization", "Bearer $apiToken")
                }.build()
            Timber.i("RomM request: %s", request.url)
            return chain.proceed(request)
        }
    }
}

class RomMException(message: String, val code: Int? = null) : Exception(message)
