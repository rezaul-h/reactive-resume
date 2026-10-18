/* The web's subsetter configuration: harfbuzzjs's config-override-subset.h, on top of HB_TINY (see build.rs). */
#undef HB_NO_CFF
#undef HB_NO_OT_FONT_CFF
#undef HB_NO_SUBSET_CFF
#undef HB_NO_SUBSET_LAYOUT
#undef HB_NO_VAR
#undef HB_NO_STYLE
#undef HB_NO_VERTICAL

/* Native only: the apps can subset on several threads; atomics don't change the output. */
#undef HB_NO_MT
