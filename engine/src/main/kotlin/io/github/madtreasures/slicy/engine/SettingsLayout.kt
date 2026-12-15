package io.github.madtreasures.slicy.engine

/**
 * A group of related options. [title] is the English title of Bambu Studio's settings dialog; the
 * engine knows its translation (see [EngineSession.localize]).
 */
class SettingsGroup(val title: String, val keys: List<String>)

class SettingsPage(val title: String, val groups: List<SettingsGroup>) {
    val keys: List<String> get() = groups.flatMap { it.keys }
}

/**
 * Which options the app offers and how they are grouped. The arrangement follows the settings
 * dialog of Bambu Studio, without the options that make no sense on a phone (scripts, notes)
 * and without the rarely used experimental ones.
 */
object SettingsLayout {
    private fun group(title: String, vararg keys: String) = SettingsGroup(title, keys.toList())

    /**
     * The options that most prints need, shown first. Those whose name says little on its own
     * ("Enable", "Type") stand under the title of the group that they belong to.
     */
    val essentials: List<SettingsGroup> = listOf(
        group(
            "",
            "layer_height", "wall_loops", "top_shell_layers", "bottom_shell_layers",
            "sparse_infill_density", "sparse_infill_pattern", "seam_position", "brim_type",
        ),
        group("Support", "enable_support", "support_type", "support_on_build_plate_only"),
        group("Prime tower", "enable_prime_tower"),
        group("Special mode", "print_sequence", "timelapse_type"),
    )

    /** The (English) title of the group in which the settings dialog shows a process option, or null. */
    fun groupOf(key: String): String? =
        process.asSequence().flatMap { it.groups }.firstOrNull { key in it.keys }?.title?.takeIf { it.isNotEmpty() }

    val process: List<SettingsPage> = listOf(
        SettingsPage(
            "Quality",
            listOf(
                group("Layer height", "layer_height", "initial_layer_print_height"),
                group(
                    "Line width",
                    "line_width", "initial_layer_line_width", "outer_wall_line_width", "inner_wall_line_width",
                    "top_surface_line_width", "sparse_infill_line_width", "internal_solid_infill_line_width", "support_line_width",
                ),
                group(
                    "Seam",
                    "seam_position", "seam_placement_away_from_overhangs", "seam_gap", "seam_slope_type",
                    "seam_slope_conditional", "scarf_angle_threshold", "seam_slope_entire_loop", "seam_slope_steps",
                    "seam_slope_inner_walls", "wipe_speed", "role_base_wipe_speed",
                ),
                group(
                    "Precision",
                    "slice_closing_radius", "resolution", "enable_arc_fitting", "xy_hole_compensation", "xy_contour_compensation",
                    "elefant_foot_compensation", "precise_outer_wall", "precise_z_height",
                ),
                group("Ironing", "ironing_type", "ironing_pattern", "ironing_speed", "ironing_flow", "ironing_spacing", "ironing_direction"),
                group(
                    "Wall generator",
                    "wall_generator", "wall_transition_angle", "wall_transition_filter_deviation", "wall_transition_length",
                    "wall_distribution_count", "min_bead_width", "min_feature_size",
                ),
                group(
                    "Advanced",
                    "wall_sequence", "is_infill_first", "bridge_flow", "thick_bridges", "print_flow_ratio",
                    "top_solid_infill_flow_ratio", "initial_layer_flow_ratio", "top_one_wall_type", "top_area_threshold",
                    "only_one_wall_first_layer", "detect_overhang_wall", "reduce_crossing_wall", "max_travel_detour_distance",
                ),
            ),
        ),
        SettingsPage(
            "Strength",
            listOf(
                group("Walls", "wall_loops", "alternate_extra_wall", "embedding_wall_into_infill", "detect_thin_wall"),
                group(
                    "Top/bottom shells",
                    "interface_shells", "top_surface_pattern", "top_shell_layers", "top_shell_thickness", "bottom_surface_pattern",
                    "bottom_shell_layers", "bottom_shell_thickness", "internal_solid_infill_pattern",
                ),
                group(
                    "Sparse infill",
                    "sparse_infill_density", "sparse_infill_pattern", "sparse_infill_anchor", "sparse_infill_anchor_max",
                    "filter_out_gap_fill",
                ),
                group(
                    "Advanced",
                    "infill_wall_overlap", "infill_direction", "bridge_angle", "minimum_sparse_infill_area", "infill_combination",
                    "detect_narrow_internal_solid_infill", "ensure_vertical_shell_thickness", "detect_floating_vertical_shell",
                ),
            ),
        ),
        SettingsPage(
            "Speed",
            listOf(
                group("Initial layer speed", "initial_layer_speed", "initial_layer_infill_speed"),
                group(
                    "Other layers speed",
                    "outer_wall_speed", "inner_wall_speed", "small_perimeter_speed", "small_perimeter_threshold",
                    "sparse_infill_speed", "internal_solid_infill_speed", "vertical_shell_speed", "top_surface_speed",
                    "enable_overhang_speed", "overhang_1_4_speed", "overhang_2_4_speed", "overhang_3_4_speed", "overhang_4_4_speed",
                    "overhang_totally_speed", "bridge_speed", "gap_infill_speed", "support_speed", "support_interface_speed",
                ),
                group("Travel speed", "travel_speed"),
                group(
                    "Acceleration",
                    "default_acceleration", "travel_acceleration", "initial_layer_travel_acceleration", "initial_layer_acceleration",
                    "outer_wall_acceleration", "inner_wall_acceleration", "top_surface_acceleration", "sparse_infill_acceleration",
                ),
            ),
        ),
        SettingsPage(
            "Support",
            listOf(
                group(
                    "Support",
                    "enable_support", "support_type", "support_style", "support_threshold_angle", "support_on_build_plate_only",
                    "support_critical_regions_only", "support_remove_small_overhang",
                ),
                group("Raft", "raft_layers", "raft_contact_distance"),
                group("Support filament", "support_filament", "support_interface_filament", "support_interface_not_for_body"),
                group(
                    "Advanced",
                    "raft_first_layer_density", "raft_first_layer_expansion", "tree_support_wall_count", "support_top_z_distance",
                    "support_bottom_z_distance", "support_base_pattern", "support_base_pattern_spacing", "support_angle",
                    "support_interface_top_layers", "support_interface_bottom_layers", "support_interface_pattern",
                    "support_interface_spacing", "support_bottom_interface_spacing", "support_expansion",
                    "support_object_xy_distance", "support_object_first_layer_gap", "bridge_no_support", "max_bridge_length",
                    "independent_support_layer_height",
                ),
                group(
                    "Tree Support",
                    "tree_support_branch_distance", "tree_support_branch_diameter", "tree_support_branch_angle",
                    "tree_support_branch_diameter_angle",
                ),
            ),
        ),
        SettingsPage(
            "Others",
            listOf(
                group("Bed adhension", "skirt_loops", "skirt_height", "skirt_distance", "brim_type", "brim_width", "brim_object_gap"),
                group(
                    "Prime tower",
                    "enable_prime_tower", "prime_tower_width", "prime_tower_brim_width", "prime_tower_infill_gap",
                    "prime_tower_rib_wall", "prime_tower_extra_rib_length", "prime_tower_rib_width", "prime_tower_fillet_wall",
                    "prime_tower_skip_points", "prime_tower_enable_framework",
                ),
                group("Flush options", "flush_into_infill", "flush_into_objects", "flush_into_support"),
                group(
                    "Special mode",
                    "slicing_mode", "print_sequence", "spiral_mode", "spiral_mode_smooth", "spiral_mode_max_xy_smoothing",
                    "timelapse_type", "fuzzy_skin", "fuzzy_skin_point_distance", "fuzzy_skin_thickness",
                ),
                group("G-code output", "reduce_infill_retraction_mode", "exclude_object"),
            ),
        ),
    )

    /** Options of a filament, apart from the bed temperature (see [bedTemperatureKeys]). */
    val filament: List<SettingsPage> = listOf(
        SettingsPage(
            "Filament",
            listOf(
                group("Print temperature", "nozzle_temperature_initial_layer", "nozzle_temperature"),
                group(
                    "Basic information",
                    "filament_flow_ratio", "filament_max_volumetric_speed", "filament_density", "filament_cost",
                    "temperature_vitrification",
                ),
            ),
        ),
        SettingsPage(
            "Cooling",
            listOf(
                group(
                    "Part cooling fan",
                    "close_fan_the_first_x_layers", "fan_min_speed", "fan_cooling_layer_time", "fan_max_speed",
                    "slow_down_layer_time", "reduce_fan_stop_start_freq", "slow_down_for_layer_cooling", "slow_down_min_speed",
                    "enable_overhang_bridge_fan", "overhang_fan_threshold", "overhang_fan_speed",
                ),
                group("Exhaust fan", "activate_air_filtration", "during_print_exhaust_fan_speed", "complete_print_exhaust_fan_speed"),
            ),
        ),
        SettingsPage(
            "Setting Overrides",
            listOf(
                group(
                    "Retraction",
                    "filament_retraction_length", "filament_z_hop", "filament_z_hop_types", "filament_retraction_speed",
                    "filament_deretraction_speed", "filament_retraction_minimum_travel", "filament_retract_when_changing_layer",
                    "filament_wipe", "filament_wipe_distance", "filament_retract_before_wipe",
                ),
            ),
        ),
    )

    /** The options that hold the bed temperature (first layer, other layers) of a filament for a kind of plate. */
    fun bedTemperatureKeys(bedTypeKey: String): List<String> = when (bedTypeKey) {
        "Cool Plate" -> listOf("cool_plate_temp_initial_layer", "cool_plate_temp")
        "Engineering Plate" -> listOf("eng_plate_temp_initial_layer", "eng_plate_temp")
        "High Temp Plate" -> listOf("hot_plate_temp_initial_layer", "hot_plate_temp")
        "Textured PEI Plate" -> listOf("textured_plate_temp_initial_layer", "textured_plate_temp")
        "Supertack Plate" -> listOf("supertack_plate_temp_initial_layer", "supertack_plate_temp")
        else -> emptyList()
    }

    /** English title of the group with the bed temperatures. */
    const val BED_TEMPERATURE_TITLE = "Bed temperature"
}
