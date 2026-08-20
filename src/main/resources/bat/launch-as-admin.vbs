Option Explicit

Dim fileSystem, shell, scriptDirectory, javaPath, jarPath, arguments
Set fileSystem = CreateObject("Scripting.FileSystemObject")
Set shell = CreateObject("Shell.Application")

scriptDirectory = fileSystem.GetParentFolderName(WScript.ScriptFullName)
javaPath = "C:\Program Files\Java\jdk-25.0.4\bin\javaw.exe"
jarPath = fileSystem.BuildPath(scriptDirectory, "hs-script_v4.16.3-GA.jar")

If Not fileSystem.FileExists(javaPath) Then
    WScript.Echo "javaw.exe was not found: " & javaPath
    WScript.Quit 1
End If

If Not fileSystem.FileExists(jarPath) Then
    WScript.Echo "The script JAR was not found: " & jarPath
    WScript.Quit 1
End If

arguments = "-Djna.library.path=""" & scriptDirectory & """ -jar """ & jarPath & """"
shell.ShellExecute javaPath, arguments, scriptDirectory, "runas", 1
