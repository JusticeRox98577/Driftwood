package org.oceanlive.nova.road

import org.oceanlive.nova.icc.VhalProps

/**
 * Typed handles over [VhalProps.ADAS_VIEW]: the eight object slots and the scene signals. The ids are irregular, so
 * everything is looked up by name (RoadPropsTest checks each resolves, against the public catalog too).
 */
object RoadProps {
    private fun p(name: String): VhalProps.Prop = VhalProps.adasViewByName.getValue("FISKER_BUS2_ADAS_$name")

    /** One object slot's signals. */
    data class SlotProps(
        val n: Int,
        val longDist: VhalProps.Prop,
        val latDist: VhalProps.Prop,
        val longSign: VhalProps.Prop,
        val latSign: VhalProps.Prop,
        val width: VhalProps.Prop,
        val length: VhalProps.Prop,
        val height: VhalProps.Prop,
        val id: VhalProps.Prop,
        val conf: VhalProps.Prop,
        val classConf: VhalProps.Prop,
        val classification: VhalProps.Prop,
        val brakeLight: VhalProps.Prop,
        val heading: VhalProps.Prop,
    ) {
        val all: List<VhalProps.Prop> get() = listOf(longDist, latDist, longSign, latSign, width, length, height, id, conf,
            classConf, classification, brakeLight, heading)
    }

    const val SLOT_COUNT = 8

    val SLOTS: List<SlotProps> = (1..SLOT_COUNT).map { n ->
        SlotProps(
            n,
            longDist = p("OBJ${n}_LONGDIST"), latDist = p("OBJ${n}_LATDIST"),
            longSign = p("OBJ${n}_LONGDISTSIGN"), latSign = p("OBJ${n}_LATDISTSIGN"),
            width = p("OBJ${n}_WIDTH"), length = p("OBJ${n}_LENGTH"), height = p("OBJ${n}_HEIGHT"),
            id = p("OBJ${n}_ID"), conf = p("OBJ${n}_CONF"), classConf = p("OBJ${n}_CLASSCONF"),
            classification = p("OBJ${n}_CLASSIFICATION"),
            brakeLight = p("VVP_ICC_OBJ${n}BRKLGHT"), heading = p("VVP_ICC_OBJ${n}HDNG"),
        )
    }

    fun slot(n: Int): SlotProps = SLOTS[n - 1]

    /** The scene signals (lanes, the object count, cruise gap and targets, road works, the ego lane's extras). */
    object Scene {
        val OBJNR = p("OBJNR")
        val LEFT_LANE_TYPE = p("LEFTLANETYPE")
        val RIGHT_LANE_TYPE = p("RIGHTLANETYPE")
        val LANE_MARKING_DISTANCE = p("LANEMARKINGDISTANCE")
        val LANE_MARKING_TYPE = p("LANEMARKINGTYPE")
        val CONSTRUCTION_TYPE = p("CONSTRUCTIONOBJECTTYPE")
        val CONSTRUCTION_DIST = p("CONSTRUCTIONOBJECTDST")
        val LEFT_LANE_WIDTH = p("LEFTLANEWIDTH")
        val RIGHT_LANE_WIDTH = p("RIGHTLANEWIDTH")
        val REAL_LANE_WIDTH = p("REALLANEWIDTH")
        val LANE_CURVATURE = p("LANECRVT")
        val ACC_GAP = p("TIGAPSET_ACC")
        val EGO_LANE_TYPE = p("TLR_EGOLANETYP")
        val EGO_LANE_STATUS = p("TLR_EGOLANESTS")
        val EGO_LANE_COLOR = p("TLR_EGOLANECOLOR")
        val EGO_DECEL_LANE = p("EGODECELLANE")
        val EGO_CARPOOL_LANE = p("EGOCARPOOLLANE")
        /** The adaptive cruise's primary target (the object id of the car it follows), the next one, and its state. */
        val ACC_PRIMARY_TARGET = p("ACCPRIMTGTID")
        val ACC_SECOND_TARGET = p("ACCSCNDTGTID")
        val ACC_STATE = p("STS_ACC_ICC")

        val ALL: List<VhalProps.Prop> = listOf(OBJNR, LEFT_LANE_TYPE, RIGHT_LANE_TYPE, LANE_MARKING_DISTANCE,
            LANE_MARKING_TYPE, CONSTRUCTION_TYPE, CONSTRUCTION_DIST, LEFT_LANE_WIDTH, RIGHT_LANE_WIDTH, REAL_LANE_WIDTH,
            LANE_CURVATURE, ACC_GAP, EGO_LANE_TYPE, EGO_LANE_STATUS, EGO_LANE_COLOR, EGO_DECEL_LANE, EGO_CARPOOL_LANE,
            ACC_PRIMARY_TARGET, ACC_SECOND_TARGET, ACC_STATE)
    }

    /**
     * The blind spot warnings, left and right: not drawn, only for [RoadSideCheck]. Ordinary readable properties, read
     * through the bridge's ordinary path, so not in [ALL].
     */
    val BLIND_SPOT: List<VhalProps.Prop> by lazy {
        listOf("LEDISPREQ", "RIDISPREQ").map { VhalProps.byName.getValue("FISKER_BUS2_ADAS_BSD_CID_$it") }
    }

    /** Every property the Road view draws from. */
    val ALL: List<VhalProps.Prop> by lazy { SLOTS.flatMap { it.all } + Scene.ALL }

    /** The slot a property belongs to (null: a scene signal). */
    val slotOf: Map<String, Int> by lazy { SLOTS.flatMap { s -> s.all.map { it.name to s.n } }.toMap() }
}
