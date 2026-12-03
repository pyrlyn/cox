// The glob pattern matcher. Permission rules and the file search must read a pattern the same way, and neither may
// depend on the other, so the matcher sits below both and depends on nothing.
plugins {
    id("cox.module")
}
