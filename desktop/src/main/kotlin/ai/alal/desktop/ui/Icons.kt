package ai.alal.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The icons this app uses, as path data, so the full Material icon library (tens of
 * megabytes) is not bundled. The shapes are Google's Material Icons (Apache License 2.0).
 */
object AlalIcons {
    val Chat: ImageVector by lazy {
        materialIcon("Chat", mirror = true,
            "M4,4 h16 v12 L5.17,16 L4,17.17 L4,4 m0,-2 c-1.1,0,-1.99,0.9,-1.99,2 L2,22 l4,-4 h14 c1.1,0,2,-0.9,2,-2 L22,4 c0,-1.1,-0.9,-2,-2,-2 L4,2 Z M6,12 h8 v2 L6,14 v-2 Z M6,9 h12 v2 L6,11 L6,9 Z M6,6 h12 v2 L6,8 L6,6 Z",
        )
    }

    val Models: ImageVector by lazy {
        materialIcon("Models", mirror = false,
            "M15,9 L9,9 v6 h6 L15,9 Z M13,13 h-2 v-2 h2 v2 Z M21,11 L21,9 h-2 L19,7 c0,-1.1,-0.9,-2,-2,-2 h-2 L15,3 h-2 v2 h-2 L11,3 L9,3 v2 L7,5 c-1.1,0,-2,0.9,-2,2 v2 L3,9 v2 h2 v2 L3,13 v2 h2 v2 c0,1.1,0.9,2,2,2 h2 v2 h2 v-2 h2 v2 h2 v-2 h2 c1.1,0,2,-0.9,2,-2 v-2 h2 v-2 h-2 v-2 h2 Z M17,17 L7,17 L7,7 h10 v10 Z",
        )
    }

    val Documents: ImageVector by lazy {
        materialIcon("Documents", mirror = false,
            "M8,16 h8 v2 L8,18 Z M8,12 h8 v2 L8,14 Z M14,2 L6,2 c-1.1,0,-2,0.9,-2,2 v16 c0,1.1,0.89,2,1.99,2 L18,22 c1.1,0,2,-0.9,2,-2 L20,8 l-6,-6 Z M18,20 L6,20 L6,4 h7 v5 h5 v11 Z",
        )
    }

    val Images: ImageVector by lazy {
        materialIcon("Images", mirror = false,
            "M19,5 v14 L5,19 L5,5 h14 m0,-2 L5,3 c-1.1,0,-2,0.9,-2,2 v14 c0,1.1,0.9,2,2,2 h14 c1.1,0,2,-0.9,2,-2 L21,5 c0,-1.1,-0.9,-2,-2,-2 Z M14.14,11.86 l-3,3.87 L9,13.14 L6,17 h12 l-3.86,-5.14 Z",
        )
    }

    val Agent: ImageVector by lazy {
        materialIcon("Agent", mirror = false,
            "M20,9 V7 c0,-1.1,-0.9,-2,-2,-2 h-3 c0,-1.66,-1.34,-3,-3,-3 S9,3.34,9,5 H6 C4.9,5,4,5.9,4,7 v2 c-1.66,0,-3,1.34,-3,3 s1.34,3,3,3 v4 c0,1.1,0.9,2,2,2 h12 c1.1,0,2,-0.9,2,-2 v-4 c1.66,0,3,-1.34,3,-3 S21.66,9,20,9 Z M18,19 L6,19 V7 h12 V19 Z M9,13 c-0.83,0,-1.5,-0.67,-1.5,-1.5 S8.17,10,9,10 s1.5,0.67,1.5,1.5 S9.83,13,9,13 Z M16.5,11.5 c0,0.83,-0.67,1.5,-1.5,1.5 s-1.5,-0.67,-1.5,-1.5 S14.17,10,15,10 S16.5,10.67,16.5,11.5 Z M8,15 h8 v2 H8 V15 Z",
        )
    }

    val Voice: ImageVector by lazy {
        materialIcon("Voice", mirror = false,
            "M12,14 c1.66,0,3,-1.34,3,-3 V5 c0,-1.66,-1.34,-3,-3,-3 S9,3.34,9,5 v6 C9,12.66,10.34,14,12,14 Z",
            "M17,11 c0,2.76,-2.24,5,-5,5 s-5,-2.24,-5,-5 H5 c0,3.53,2.61,6.43,6,6.92 V21 h2 v-3.08 c3.39,-0.49,6,-3.39,6,-6.92 H17 Z",
        )
    }

    val Settings: ImageVector by lazy {
        materialIcon("Settings", mirror = false,
            "M19.43,12.98 c0.04,-0.32,0.07,-0.64,0.07,-0.98 c0,-0.34,-0.03,-0.66,-0.07,-0.98 l2.11,-1.65 c0.19,-0.15,0.24,-0.42,0.12,-0.64 l-2,-3.46 c-0.09,-0.16,-0.26,-0.25,-0.44,-0.25 c-0.06,0,-0.12,0.01,-0.17,0.03 l-2.49,1 c-0.52,-0.4,-1.08,-0.73,-1.69,-0.98 l-0.38,-2.65 C14.46,2.18,14.25,2,14,2 h-4 c-0.25,0,-0.46,0.18,-0.49,0.42 l-0.38,2.65 c-0.61,0.25,-1.17,0.59,-1.69,0.98 l-2.49,-1 c-0.06,-0.02,-0.12,-0.03,-0.18,-0.03 c-0.17,0,-0.34,0.09,-0.43,0.25 l-2,3.46 c-0.13,0.22,-0.07,0.49,0.12,0.64 l2.11,1.65 c-0.04,0.32,-0.07,0.65,-0.07,0.98 c0,0.33,0.03,0.66,0.07,0.98 l-2.11,1.65 c-0.19,0.15,-0.24,0.42,-0.12,0.64 l2,3.46 c0.09,0.16,0.26,0.25,0.44,0.25 c0.06,0,0.12,-0.01,0.17,-0.03 l2.49,-1 c0.52,0.4,1.08,0.73,1.69,0.98 l0.38,2.65 c0.03,0.24,0.24,0.42,0.49,0.42 h4 c0.25,0,0.46,-0.18,0.49,-0.42 l0.38,-2.65 c0.61,-0.25,1.17,-0.59,1.69,-0.98 l2.49,1 c0.06,0.02,0.12,0.03,0.18,0.03 c0.17,0,0.34,-0.09,0.43,-0.25 l2,-3.46 c0.12,-0.22,0.07,-0.49,-0.12,-0.64 l-2.11,-1.65 Z M17.45,11.27 c0.04,0.31,0.05,0.52,0.05,0.73 c0,0.21,-0.02,0.43,-0.05,0.73 l-0.14,1.13 l0.89,0.7 l1.08,0.84 l-0.7,1.21 l-1.27,-0.51 l-1.04,-0.42 l-0.9,0.68 c-0.43,0.32,-0.84,0.56,-1.25,0.73 l-1.06,0.43 l-0.16,1.13 l-0.2,1.35 h-1.4 l-0.19,-1.35 l-0.16,-1.13 l-1.06,-0.43 c-0.43,-0.18,-0.83,-0.41,-1.23,-0.71 l-0.91,-0.7 l-1.06,0.43 l-1.27,0.51 l-0.7,-1.21 l1.08,-0.84 l0.89,-0.7 l-0.14,-1.13 c-0.03,-0.31,-0.05,-0.54,-0.05,-0.74 s0.02,-0.43,0.05,-0.73 l0.14,-1.13 l-0.89,-0.7 l-1.08,-0.84 l0.7,-1.21 l1.27,0.51 l1.04,0.42 l0.9,-0.68 c0.43,-0.32,0.84,-0.56,1.25,-0.73 l1.06,-0.43 l0.16,-1.13 l0.2,-1.35 h1.39 l0.19,1.35 l0.16,1.13 l1.06,0.43 c0.43,0.18,0.83,0.41,1.23,0.71 l0.91,0.7 l1.06,-0.43 l1.27,-0.51 l0.7,1.21 l-1.07,0.85 l-0.89,0.7 l0.14,1.13 Z M12,8 c-2.21,0,-4,1.79,-4,4 s1.79,4,4,4 s4,-1.79,4,-4 s-1.79,-4,-4,-4 Z M12,14 c-1.1,0,-2,-0.9,-2,-2 s0.9,-2,2,-2 s2,0.9,2,2 s-0.9,2,-2,2 Z",
        )
    }

    val Speak: ImageVector by lazy {
        materialIcon("Speak", mirror = true,
            "M3,9 v6 h4 l5,5 V4 L7,9 H3 Z M16.5,12 c0,-1.77,-1.02,-3.29,-2.5,-4.03 v8.05 C15.48,15.29,16.5,13.77,16.5,12 Z M14,3.23 v2.06 c2.89,0.86,5,3.54,5,6.71 s-2.11,5.85,-5,6.71 v2.06 c4.01,-0.91,7,-4.49,7,-8.77 S18.01,4.14,14,3.23 Z",
        )
    }

    val Mail: ImageVector by lazy {
        materialIcon("Mail", mirror = false,
            "M22,6 c0,-1.1,-0.9,-2,-2,-2 H4 c-1.1,0,-2,0.9,-2,2 v12 c0,1.1,0.9,2,2,2 h16 c1.1,0,2,-0.9,2,-2 V6 Z M20,6 l-8,5 l-8,-5 h16 Z M20,18 H4 V8 l8,5 l8,-5 v10 Z",
        )
    }

    val Send: ImageVector by lazy {
        materialIcon("Send", mirror = true,
            "M2.01,21 L23,12 L2.01,3 L2,10 l15,2 l-15,2 Z",
        )
    }

    val Stop: ImageVector by lazy {
        materialIcon("Stop", mirror = false,
            "M6,6 h12 v12 H6 Z",
        )
    }

    val Add: ImageVector by lazy {
        materialIcon("Add", mirror = false,
            "M19,13 h-6 v6 h-2 v-6 H5 v-2 h6 V5 h2 v6 h6 v2 Z",
        )
    }

    val FolderOpen: ImageVector by lazy {
        materialIcon("FolderOpen", mirror = false,
            "M20,6 h-8 l-2,-2 L4,4 c-1.1,0,-1.99,0.9,-1.99,2 L2,18 c0,1.1,0.9,2,2,2 h16 c1.1,0,2,-0.9,2,-2 L22,8 c0,-1.1,-0.9,-2,-2,-2 Z M20,18 L4,18 L4,8 h16 v10 Z",
        )
    }

    val ExpandMore: ImageVector by lazy {
        materialIcon("ExpandMore", mirror = false,
            "M16.59,8.59 L12,13.17 L7.41,8.59 L6,10 l6,6 l6,-6 Z",
        )
    }

    val ExpandLess: ImageVector by lazy {
        materialIcon("ExpandLess", mirror = false,
            "M12,8 l-6,6 l1.41,1.41 L12,10.83 l4.59,4.58 L18,14 Z",
        )
    }

    /** A pointer: Alal operating other programs. */
    val Control: ImageVector by lazy {
        materialIcon("Control", mirror = false,
            "M7,2 l12,11.2 l-5.8,0.5 l3.3,7.3 l-2.2,1 l-3.2,-7.4 L7,18.5 V2 Z",
        )
    }

    val Error: ImageVector by lazy {
        materialIcon("Error", mirror = false,
            "M11,15 h2 v2 h-2 v-2 Z M11,7 h2 v6 h-2 L11,7 Z M11.99,2 C6.47,2,2,6.48,2,12 s4.47,10,9.99,10 C17.52,22,22,17.52,22,12 S17.52,2,11.99,2 Z M12,20 c-4.42,0,-8,-3.58,-8,-8 s3.58,-8,8,-8 s8,3.58,8,8 s-3.58,8,-8,8 Z",
        )
    }

}

private fun materialIcon(name: String, mirror: Boolean, vararg paths: String): ImageVector =
    ImageVector.Builder(
        name = name, defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f, autoMirror = mirror,
    ).apply {
        paths.forEach { addPath(pathData = addPathNodes(it), fill = SolidColor(Color.Black)) }
    }.build()
