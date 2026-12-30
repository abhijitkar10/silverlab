import Foundation

/// A pose to copy. `file` names its outline in assets/poses, which tools/poses.py draws.
final class Pose {
    let file: String, scene: String, name: String, tip: String
    init(file: String, scene: String, name: String, tip: String) { self.file = file; self.scene = scene; self.name = name; self.tip = tip }
}

func poses(list: String) -> [Pose] {
    list.split(whereSeparator: \.isNewline).map { $0.components(separatedBy: "\t") }.filter { $0.count >= 4 }.map { Pose(file: $0[0], scene: $0[1], name: $0[2], tip: $0[3]) }
}

/// Where you are or who is there, and what that covers.
let SCENES: [(String, String)] = [
    ("Men", "Instagram style"), ("Women", "Instagram style"),
    ("Standing", "On your own"), ("Wall", "Something to lean on"), ("Sitting", "Steps, chair or floor"), ("Café", "At a table"),
    ("Travel", "Views and landmarks"), ("Beach", "Sand and water"), ("Work", "Profile pictures"), ("Close-up", "Head and shoulders"),
    ("Selfie", "Front camera"), ("Couple", "Two people"), ("Friends", "Three or more"), ("Family", "With children")]

/// Scenes that suit who is in view. ponytail: counts faces only, so it can't tell a beach from a café.
func scenes(faces: Int, selfie: Bool) -> [(String, String)] {
    let names = selfie ? ["Selfie"] : faces == 1 ? ["Men", "Women", "Standing", "Close-up"] : faces == 2 ? ["Couple"] : faces > 2 ? ["Friends", "Family"] : []
    return names.map { name in SCENES.first { $0.0 == name }! }
}
