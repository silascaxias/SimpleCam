package com.silas.simplecam

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Diagnostico do aparelho: decodificadores e se o HD da camera dupla (1920x2160) cabe neles. */
@Composable
fun DiagScreen(text: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().background(BG).verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 16.dp)) {
        Title("Diagnóstico do aparelho", 26)
        Spacer(Modifier.height(12.dp))
        Text(text, color = Color(0xFFD5DAE5), fontSize = 14.sp, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(12.dp))
        PrimaryButton("Voltar", onBack, Modifier.fillMaxWidth().height(64.dp))
    }
}
