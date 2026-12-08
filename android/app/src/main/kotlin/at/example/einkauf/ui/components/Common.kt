package at.example.einkauf.ui.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import at.example.einkauf.R
import at.example.einkauf.core.Category
import at.example.einkauf.data.api.ApiException
import java.io.IOException

@StringRes
fun Category.label(): Int = when (this) {
    Category.OBST_GEMUESE -> R.string.category_obst_gemuese
    Category.BROT_BACKWAREN -> R.string.category_brot_backwaren
    Category.MILCHPRODUKTE -> R.string.category_milchprodukte
    Category.FLEISCH_FISCH -> R.string.category_fleisch_fisch
    Category.TIEFKUEHL -> R.string.category_tiefkuehl
    Category.VORRAT -> R.string.category_vorrat
    Category.GETRAENKE -> R.string.category_getraenke
    Category.SUESSES_SNACKS -> R.string.category_suesses_snacks
    Category.DROGERIE -> R.string.category_drogerie
    Category.SONSTIGES -> R.string.category_sonstiges
}

/** Maps errors to user-facing messages (texts only from resources). */
@StringRes
fun Throwable.messageRes(): Int = when (this) {
    is IOException -> R.string.error_network
    is ApiException -> when {
        code == "invalid_credentials" -> R.string.error_invalid_credentials
        code == "email_taken" -> R.string.error_email_taken
        code == "invalid_invite_code" -> R.string.error_invite
        status == 429 -> R.string.error_rate_limited
        status == 400 -> R.string.error_invalid_input
        else -> R.string.error_generic
    }
    else -> R.string.error_generic
}

@Composable
fun errorText(@StringRes res: Int?): String? = res?.let { stringResource(it) }
