package app.silverlab

/** A pose to copy. [file] names its outline in assets/poses, which tools/poses.py draws. */
class Pose(val file: String, val scene: String, val name: String, val tip: String)

fun poses(list: String) = list.lines().filter { it.isNotBlank() }.map { val (file, scene, name, tip) = it.split('\t'); Pose(file, scene, name, tip) }

/** Where you are or who is there, and what that covers. */
val SCENES = listOf(
    "Men" to "Instagram style", "Women" to "Instagram style",
    "Standing" to "On your own", "Wall" to "Something to lean on", "Sitting" to "Steps, chair or floor", "Café" to "At a table",
    "Travel" to "Views and landmarks", "Beach" to "Sand and water", "Work" to "Profile pictures", "Close-up" to "Head and shoulders",
    "Selfie" to "Front camera", "Couple" to "Two people", "Friends" to "Three or more", "Family" to "With children")

/** Scenes that suit who is in view. ponytail: counts faces only, so it can't tell a beach from a café. */
fun scenes(faces: Int, selfie: Boolean) = when {
    selfie -> listOf("Selfie")
    faces == 1 -> listOf("Men", "Women", "Standing", "Close-up")
    faces == 2 -> listOf("Couple")
    faces > 2 -> listOf("Friends", "Family")
    else -> emptyList()
}.map { name -> SCENES.first { it.first == name } }
