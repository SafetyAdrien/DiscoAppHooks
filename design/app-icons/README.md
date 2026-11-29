# App icons ("Calques")

Sources of the 18 launcher icons offered in Paramètres › Icône d'App.

- `*.svg`: masked previews (also the legacy icons for Android < 8)
- `glass.py`: Liquid Glass renderer (refraction, chromatic aberration,
  Fresnel, rim light, specular, drop shadow), after liquid-glass.ybouane.com
- `gen_android.py`: writes the Android resources (adaptive icons, WebP
  layers for the effect styles, monochrome layer, legacy PNGs)

Regenerate (needs Python 3 with numpy and Pillow, and `rsvg-convert`):

    python3 design/app-icons/glass.py design/app-icons/lg.png blurple
    python3 design/app-icons/glass.py design/app-icons/lg_flat.png flat
    python3 design/app-icons/gen_android.py android/app/src/main/res

Each icon is an `activity-alias` in `AndroidManifest.xml` (`.IconDefault`,
`.IconNeon`…); `ui/AppIcons.kt` lists them and switches between them.
