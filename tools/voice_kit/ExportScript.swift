//
//  ExportScript.swift
//  tools/voice_kit
//
//  Точка входа экспорта сценария: собирается вместе с VoiceEvent.swift,
//  VoiceComposer.swift и VoiceScript.swift (см. export_script.sh) и печатает
//  CSV для диктора, а с аргументом `core` — ядро (`VoiceScript.core`) по
//  строке на отрывок. Список отрывков выводится из кода приложения, поэтому
//  руками сценарий не правится — только этим экспортом.
//

import Foundation

@main
struct ExportScript {
    static func main() {
        let arguments = CommandLine.arguments.dropFirst()
        if arguments.first == "core" {
            print(VoiceScript.core.sorted(by: VoiceScript.scriptOrder).map(\.raw).joined(separator: "\n"))
            return
        }
        let language = arguments.first.flatMap(VoiceLanguage.init(rawValue:)) ?? .uz
        print(VoiceScript.csv(language), terminator: "")
    }
}
