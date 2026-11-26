package org.kson.schema

import org.kson.parser.Location

/**
 * A region of a document where more input may still go, such as a scalar being typed.  More input there may still
 * change each value the region lies in.  It may also change the object or list the region [continues], and each value
 * that object or list lies in.
 *
 * @param location where the region is
 * @param continues the location of the KSON plain object or dash list that the region directly follows, if any.  KSON
 *   ends such an object or list where no further entry of it starts, so more input in the region may still add one.
 */
class AuthoringRegion(val location: Location, val continues: Location? = null) {
    /** Whether more input here may still change the value at [valueLocation] */
    internal fun mayChange(valueLocation: Location): Boolean =
        location in valueLocation || (continues != null && continues in valueLocation)
}
