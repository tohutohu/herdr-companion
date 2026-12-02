package model

import "strings"

// Tool calls arrive as assistant text rendered by the Gateway; these are
// the shapes the Android app folds too (ToolSummary.kt).
var toolCallPrefixes = []string{
	"Read ", "Edit ", "MultiEdit ", "Write ", "NotebookEdit ", "Glob ", "Grep ",
	"WebFetch ", "WebSearch ", "Agent: ", "▸ ",
}

// IsToolCallText reports whether an assistant text block is a tool call
// rendered by the Gateway rather than prose.
func IsToolCallText(text string) bool {
	lines := strings.Split(text, "\n")
	if strings.HasPrefix(lines[0], "▸ ") || strings.HasPrefix(lines[0], "$ ") {
		return true
	}
	if len(lines) > 1 && strings.HasPrefix(lines[1], "$ ") {
		return true
	}
	if len(lines) != 1 {
		return false
	}
	for _, p := range toolCallPrefixes {
		if strings.HasPrefix(lines[0], p) {
			return true
		}
	}
	return false
}

// IsActivity reports whether b is work the apps fold away (a tool call or its
// output) rather than something said. A file block goes with the block before
// it in the message: the file a call read, or one the prose mentions.
func IsActivity(role Role, b Block) bool {
	switch {
	case b.Type == BlockInteraction:
		return false
	case role == RoleTool:
		return true
	case role == RoleAssistant:
		return b.Type == BlockText && IsToolCallText(b.Text)
	}
	return false
}
