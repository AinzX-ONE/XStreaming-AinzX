package com.xstreaming.settings.ui

import android.content.Context
import android.webkit.CookieManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xstreaming.R
import com.xstreaming.core.ui.Palette
import com.xstreaming.settings.AccountDisplay
import com.xstreaming.settings.GfnDeviceAuthClient
import com.xstreaming.settings.SavedXboxProfile
import com.xstreaming.settings.XboxProfileManager
import com.xstreaming.settings.XboxTokenStore
import com.xstreaming.settings.clearXcloudSessionData
import com.xstreaming.settings.getGfnAccountStatus
import com.xstreaming.settings.getXboxAccountStatus

@Composable
fun SectionLabel(title: String) {
    Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelLarge.copy(
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.4.sp,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 2.dp),
    )
}

@Composable
private fun signedInText(userName: String?, plan: String?): String? {
    if (userName.isNullOrEmpty()) {
        return null
    }
    val current = stringResource(R.string.current_user)
    return if (!plan.isNullOrEmpty()) "$current: $userName · $plan" else "$current: $userName"
}

@Composable
private fun WarningConfirmDialog(text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.Warning)) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.Confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.Cancel)) }
        },
    )
}

@Composable
fun GfnAccountRow(status: AccountDisplay, onStatusChanged: (AccountDisplay) -> Unit) {
    val context = LocalContext.current
    var showGfnSignIn by remember { mutableStateOf(false) }
    var showGfnSignOutConfirm by remember { mutableStateOf(false) }

    ActionRow(
        title = stringResource(R.string.GfnAccountTitle),
        description = if (status.signedIn) {
            signedInText(status.userName, status.planTitle) ?: stringResource(R.string.GfnSignedIn)
        } else {
            stringResource(R.string.GfnAccountSignedOutDesc)
        },
        onClick = {
            if (status.signedIn) {
                showGfnSignOutConfirm = true
            } else {
                showGfnSignIn = true
            }
        },
    )

    if (showGfnSignIn) {
        GfnSignInDialog(
            onDismiss = { showGfnSignIn = false },
            onSignedIn = {
                showGfnSignIn = false
                onStatusChanged(getGfnAccountStatus(context))
            },
        )
    }
    if (showGfnSignOutConfirm) {
        WarningConfirmDialog(
            text = stringResource(R.string.GfnSignOutConfirm),
            onConfirm = {
                showGfnSignOutConfirm = false
                GfnDeviceAuthClient.signOut()
                onStatusChanged(getGfnAccountStatus(context))
            },
            onDismiss = { showGfnSignOutConfirm = false },
        )
    }
}

private fun signOutOfXbox(context: Context) {
    XboxProfileManager.getActiveProfileId(context)?.let { XboxProfileManager.removeProfile(context, it) }
    clearXcloudSessionData(context)
    XboxTokenStore.clear(context)
    CookieManager.getInstance().removeAllCookies(null)
    restartAppDelayed(context)
}

@Composable
fun XboxAccountRow(status: AccountDisplay, onStatusChanged: (AccountDisplay) -> Unit) {
    val context = LocalContext.current
    var showXboxSignIn by remember { mutableStateOf(false) }
    var showXboxMsalSignIn by remember { mutableStateOf(false) }
    var showXboxSignOutConfirm by remember { mutableStateOf(false) }

    ActionRow(
        title = stringResource(R.string.XboxAccountTitle),
        description = if (status.signedIn) {
            signedInText(status.userName, status.planTitle) ?: stringResource(R.string.XcloudAccountSignedInDesc)
        } else {
            stringResource(R.string.XcloudAccountSignedOutDesc)
        },
        onClick = {
            if (status.signedIn) {
                showXboxSignOutConfirm = true
            } else {
                showXboxSignIn = true
            }
        },
    )

    if (showXboxSignIn) {
        XboxSignInDialog(
            onDismiss = { showXboxSignIn = false },
            onSignedIn = {
                showXboxSignIn = false
                onStatusChanged(getXboxAccountStatus(context))
            },
            onUseAlternateSignIn = {
                showXboxSignIn = false
                showXboxMsalSignIn = true
            },
        )
    }
    if (showXboxMsalSignIn) {
        XboxMsalSignInDialog(
            onDismiss = { showXboxMsalSignIn = false },
            onSignedIn = {
                showXboxMsalSignIn = false
                onStatusChanged(getXboxAccountStatus(context))
            },
        )
    }
    if (showXboxSignOutConfirm) {
        WarningConfirmDialog(
            text = stringResource(R.string.do_you_want_to_logout),
            onConfirm = {
                showXboxSignOutConfirm = false
                signOutOfXbox(context)
                onStatusChanged(getXboxAccountStatus(context))
            },
            onDismiss = { showXboxSignOutConfirm = false },
        )
    }
}

/**
 * Multi-Profile Xbox Switcher & Manager for Settings -> Xbox.
 * Allows adding multiple Xbox accounts, switching active profiles with one tap,
 * and deleting saved profiles without losing other accounts.
 */
@Composable
fun XboxProfilesSection(status: AccountDisplay, onStatusChanged: (AccountDisplay) -> Unit) {
    val context = LocalContext.current
    var profiles by remember(status) { mutableStateOf(XboxProfileManager.getSavedProfiles(context)) }
    var activeId by remember(status) { mutableStateOf(XboxProfileManager.getActiveProfileId(context)) }
    var showAddSignIn by remember { mutableStateOf(false) }
    var showAddMsalSignIn by remember { mutableStateOf(false) }
    var profileToDelete by remember { mutableStateOf<SavedXboxProfile?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Profil Xbox Tersimpan (${profiles.size})",
                color = Palette.textSoft,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(XboxAccent.copy(alpha = 0.18f))
                    .clickable(role = Role.Button) {
                        XboxProfileManager.prepareAddAccount(context)
                        CookieManager.getInstance().removeAllCookies(null)
                        showAddSignIn = true
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = "Tambah Profil Xbox",
                    tint = XboxAccent,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "Tambah Profil",
                    color = XboxAccent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        profiles.forEach { profile ->
            val isActive = profile.id == activeId && status.signedIn
            val cardShape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(if (isActive) XboxAccent.copy(alpha = 0.12f) else Palette.surface)
                    .border(
                        width = if (isActive) 1.5.dp else 1.dp,
                        color = if (isActive) XboxAccent else Palette.text.copy(alpha = 0.08f),
                        shape = cardShape,
                    )
                    .clickable(enabled = !isActive, role = Role.Button) {
                        if (XboxProfileManager.switchToProfile(context, profile.id)) {
                            activeId = profile.id
                            onStatusChanged(getXboxAccountStatus(context))
                            restartAppDelayed(context)
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(if (isActive) XboxAccent.copy(alpha = 0.22f) else Palette.surfaceHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Person,
                        contentDescription = null,
                        tint = if (isActive) XboxAccent else Palette.textSoft,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.gamertag,
                        color = Palette.text,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            isActive && !profile.planTitle.isNullOrEmpty() -> "Aktif · ${profile.planTitle}"
                            isActive -> "Sedang digunakan"
                            !profile.planTitle.isNullOrEmpty() -> "Ketuk untuk beralih · ${profile.planTitle}"
                            else -> "Ketuk untuk beralih ke akun ini"
                        },
                        color = if (isActive) XboxAccent else Palette.textSoft,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isActive) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = "Aktif",
                        tint = XboxAccent,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Palette.surfaceHigh)
                            .clickable(role = Role.Button) { profileToDelete = profile },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "Hapus Profil",
                            tint = Palette.textSoft,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }

    if (showAddSignIn) {
        XboxSignInDialog(
            onDismiss = {
                showAddSignIn = false
                val previous = XboxProfileManager.getSavedProfiles(context).firstOrNull()
                if (previous != null) {
                    XboxProfileManager.switchToProfile(context, previous.id)
                }
                val refreshed = getXboxAccountStatus(context)
                onStatusChanged(refreshed)
                profiles = XboxProfileManager.getSavedProfiles(context)
                activeId = XboxProfileManager.getActiveProfileId(context)
            },
            onSignedIn = {
                showAddSignIn = false
                val refreshed = getXboxAccountStatus(context)
                onStatusChanged(refreshed)
                profiles = XboxProfileManager.getSavedProfiles(context)
                activeId = XboxProfileManager.getActiveProfileId(context)
                restartAppDelayed(context)
            },
            onUseAlternateSignIn = {
                showAddSignIn = false
                showAddMsalSignIn = true
            },
        )
    }

    if (showAddMsalSignIn) {
        XboxMsalSignInDialog(
            onDismiss = {
                showAddMsalSignIn = false
                val previous = XboxProfileManager.getSavedProfiles(context).firstOrNull()
                if (previous != null) {
                    XboxProfileManager.switchToProfile(context, previous.id)
                }
                val refreshed = getXboxAccountStatus(context)
                onStatusChanged(refreshed)
                profiles = XboxProfileManager.getSavedProfiles(context)
                activeId = XboxProfileManager.getActiveProfileId(context)
            },
            onSignedIn = {
                showAddMsalSignIn = false
                val refreshed = getXboxAccountStatus(context)
                onStatusChanged(refreshed)
                profiles = XboxProfileManager.getSavedProfiles(context)
                activeId = XboxProfileManager.getActiveProfileId(context)
                restartAppDelayed(context)
            },
        )
    }

    profileToDelete?.let { target ->
     androidx.compose.material3.AlertDialog(
         onDismissRequest = { profileToDelete = null },
         text = { androidx.compose.material3.Text("Hapus profil tersimpan \"${target.gamertag}\"?") },
         confirmButton = {
             androidx.compose.material3.TextButton(
                 onClick = {
                     XboxProfileManager.removeProfile(context, target.id)
                     profiles = XboxProfileManager.getSavedProfiles(context)
                     profileToDelete = null
                 },
             ) {
                 androidx.compose.material3.Text("Hapus")
             }
         },
         dismissButton = {
             androidx.compose.material3.TextButton(
                 onClick = { profileToDelete = null },
             ) {
                 androidx.compose.material3.Text("Batal")
             }
         },
     )
 }

}
