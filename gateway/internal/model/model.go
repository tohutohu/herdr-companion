// Package model defines the provider-neutral DTOs returned to Android.
// Keep these small: anything provider specific must be converted to text.
package model

import (
	"strings"
	"time"
)

type Status string

const (
	StatusRunning         Status = "running"
	StatusWaitingInput    Status = "waiting_input"
	StatusWaitingApproval Status = "waiting_approval"
	StatusCompleted       Status = "completed"
	StatusIdle            Status = "idle"
	StatusFailed          Status = "failed"
	StatusOffline         Status = "offline"
)

// Notifiable reports whether entering this status should produce a push.
func (s Status) Notifiable() bool {
	switch s {
	case StatusCompleted, StatusWaitingInput, StatusWaitingApproval, StatusFailed:
		return true
	}
	return false
}

type Session struct {
	// Translation is the effective session mode, populated by the API.
	Translation   *bool  `json:"translation,omitempty"`
	OriginalTitle string `json:"originalTitle,omitempty"`
	ID            string `json:"id"` // "<provider>:<native-id>"
	Provider      string `json:"provider"`
	ProviderName  string `json:"providerName"`
	Project       string `json:"project"`
	// ProjectPath is the registered project (favorite folder) the session
	// belongs to; empty for none (docs/api.md#プロジェクト).
	ProjectPath string `json:"projectPath,omitempty"`
	// ProjectNotify is the project's notification level when it is not
	// "all": "attention" or "off".
	ProjectNotify string `json:"projectNotify,omitempty"`
	// Notify is the level the user set on this session itself ("all",
	// "attention" or "off"), which then replaces the project's; empty when
	// the session follows its project.
	Notify      string    `json:"notify,omitempty"`
	Title       string    `json:"title,omitempty"`
	Cwd         string    `json:"cwd,omitempty"`
	Status      Status    `json:"status"`
	UpdatedAt   time.Time `json:"updatedAt"`
	LastMessage string    `json:"lastMessage,omitempty"`
	Model       string    `json:"model,omitempty"`  // last used model, provider naming
	Effort      string    `json:"effort,omitempty"` // reasoning effort: low, medium, high, ...
	Mode        string    `json:"mode,omitempty"`   // display label, e.g. "Plan", "Accept edits"
	CanSend     bool      `json:"canSend"`
	// PendingModel / PendingEffort are a requested change the agent has not
	// used yet; SettingsApply says when it will ("next_request", "next_turn").
	PendingModel  string `json:"pendingModel,omitempty"`
	PendingEffort string `json:"pendingEffort,omitempty"`
	SettingsApply string `json:"settingsApply,omitempty"`
	// Error explains a failed session (e.g. its runtime exited).
	Error    string `json:"error,omitempty"`
	Archived bool   `json:"archived,omitempty"`
	// Unread means the latest turn finished and nobody has looked at the
	// session since (POST …/seen).
	Unread bool `json:"unread,omitempty"`
	// CompletionRevision is internal notification deduplication state, not an API field.
	CompletionRevision string `json:"-"`
	// Context is how full the model's context window is; nil when unknown.
	Context *ContextUsage `json:"context,omitempty"`
	// Cost is what the session's tokens are worth; nil when nothing is known.
	Cost *Cost `json:"cost,omitempty"`
	// Background is the work still running behind the session, whatever
	// Status says: the status follows the turn, and a task such as a dev
	// server may never end.
	Background []BackgroundTask `json:"background,omitempty"`
	// Notes are what people and watching agents left on the session for
	// whoever looks after it next (docs/api.md#メモ). The session's own
	// agent does not receive them.
	Notes []Note `json:"notes,omitempty"`
}

// Note is a short instruction left on a session for the agents that watch
// it, e.g. "answer review comments on its PR".
type Note struct {
	ID        string `json:"id"`
	SessionID string `json:"sessionId"`
	Text      string `json:"text"`
	// Author / UpdatedBy are the session id of the agent that wrote or last
	// changed the note (empty for a person or an unknown client).
	Author    string     `json:"author,omitempty"`
	UpdatedBy string     `json:"updatedBy,omitempty"`
	CreatedAt time.Time  `json:"createdAt"`
	UpdatedAt time.Time  `json:"updatedAt"`
	ExpiresAt *time.Time `json:"expiresAt,omitempty"`
}

// Kinds of BackgroundTask.
const (
	BackgroundAgent = "agent" // a subagent, workflow or teammate
	BackgroundShell = "shell" // a shell command
	BackgroundOther = "other"
)

// BackgroundTask is one piece of work a session left running.
type BackgroundTask struct {
	ID          string    `json:"id"`
	Kind        string    `json:"kind"`
	Description string    `json:"description,omitempty"`
	StartedAt   time.Time `json:"startedAt"`
}

type Role string

const (
	RoleUser      Role = "user"
	RoleAssistant Role = "assistant"
	RoleTool      Role = "tool"
	RoleSystem    Role = "system"
)

type Message struct {
	// Streaming is provider-owned: translate this message only once it closes.
	Streaming bool      `json:"-"`
	ID        string    `json:"id"`
	Role      Role      `json:"role"`
	Timestamp time.Time `json:"timestamp"`
	Blocks    []Block   `json:"blocks"`
	// Queued marks a prompt the agent has received but not taken into the
	// conversation yet (Claude Code's queue while it works). It is replaced by
	// the real entry once the agent picks it up.
	Queued bool `json:"queued,omitempty"`
}

type BlockType string

const (
	BlockText           BlockType = "text"
	BlockImage          BlockType = "image"
	BlockFile           BlockType = "file"
	BlockInteraction    BlockType = "interaction"
	BlockSessionMessage BlockType = "session_message"
)

// Block is a flat union; only fields relevant to Type are set.
// New block kinds (diff, command...) can be added later without breaking clients
// because Android falls back to rendering Text for unknown types.
type Block struct {
	Report       bool         `json:"-"`                      // only provider-authored user-facing prose may be translated
	OriginalText string       `json:"originalText,omitempty"` // display translation; provider transcript stays unchanged
	Type         BlockType    `json:"type"`
	Text         string       `json:"text,omitempty"`
	URL          string       `json:"url,omitempty"` // gateway-relative URL: an image, or the picture a file reference names
	Path         string       `json:"path,omitempty"`
	Line         int          `json:"line,omitempty"`
	Size         int64        `json:"size,omitempty"` // file: bytes
	Interaction  *Interaction `json:"interaction,omitempty"`
	SessionID    string       `json:"sessionId,omitempty"` // session_message: resolved sender
	SenderName   string       `json:"senderName,omitempty"`
	// SenderAddress is resolved from Claude's local registry before serving.
	SenderAddress string `json:"-"`
}

func TextBlock(s string) Block { return Block{Type: BlockText, Text: s} }

func ReportBlock(s string) Block { return Block{Type: BlockText, Text: s, Report: true} }

type InteractionType string

const (
	InteractionQuestions InteractionType = "questions"
	InteractionApproval  InteractionType = "approval"
)

type InteractionState string

const (
	InteractionPending  InteractionState = "pending"
	InteractionAnswered InteractionState = "answered"
	// InteractionClosed: never answered and no longer actionable (interrupted, or session not blocked).
	InteractionClosed InteractionState = "closed"
)

type Interaction struct {
	Translation *Interaction    `json:"translation,omitempty"` // display only; original controls stay unchanged
	DetailProse string          `json:"-"`                     // reason safe to translate, separate from commands and paths
	ID          string          `json:"id"`
	Type        InteractionType `json:"type"`
	// Kind refines Type for clients that give it its own look; older clients
	// ignore it and still get a working Type.
	Kind      string           `json:"kind,omitempty"`
	State     InteractionState `json:"state"`
	Title     string           `json:"title,omitempty"`
	Detail    string           `json:"detail,omitempty"`
	Questions []Question       `json:"questions,omitempty"`
	// Supported is false when the gateway can show but not answer it.
	Supported bool   `json:"supported"`
	Answer    string `json:"answer,omitempty"`
	// Decisions available for approvals (subset of approve, approve_session, deny).
	Decisions []string `json:"decisions,omitempty"`
}

// KindPlan is a finished plan waiting for the go-ahead. It is sent as
// questions (one choice per way to proceed) but counts as an approval.
const KindPlan = "plan"

// Awaits is what a pending interaction is waiting for, as the session status
// reports it.
func (ia *Interaction) Awaits() InteractionType {
	if ia.Kind == KindPlan {
		return InteractionApproval
	}
	return ia.Type
}

type QuestionType string

const (
	QuestionSelect      QuestionType = "select"
	QuestionMultiSelect QuestionType = "multiselect"
	QuestionText        QuestionType = "text"
)

type Question struct {
	ID         string       `json:"id"`
	Type       QuestionType `json:"type"`
	Header     string       `json:"header,omitempty"`
	Question   string       `json:"question"`
	Options    []Option     `json:"options,omitempty"`
	AllowOther bool         `json:"allowOther"`
	// OtherLabel names the free-text choice when "Other" would be unclear.
	OtherLabel string `json:"otherLabel,omitempty"`
}

type Option struct {
	Value       string `json:"value,omitempty"` // original selection label in a translated display snapshot
	Label       string `json:"label"`
	Description string `json:"description,omitempty"`
	// Preview is monospace text (such as an ASCII mockup) to compare options by.
	Preview string `json:"preview,omitempty"`
}

const (
	DecisionApprove        = "approve"
	DecisionApproveSession = "approve_session"
	DecisionDeny           = "deny"
)

type Answer struct {
	Selected []string `json:"selected,omitempty"`
	Text     string   `json:"text,omitempty"`
}

type InteractionResponse struct {
	InteractionID string            `json:"interactionId"`
	Answers       map[string]Answer `json:"answers,omitempty"` // question id -> answer
	Decision      string            `json:"decision,omitempty"`
}

// Input is a user message to send to an agent. Images and Files are local file
// paths already resolved from upload ids: images are attached natively where
// the agent supports it, other files are named by path in the prompt.
type Input struct {
	Text   string
	Images []string
	Files  []string
}

// Empty reports whether there is nothing to send.
func (in Input) Empty() bool {
	return strings.TrimSpace(in.Text) == "" && len(in.Images) == 0 && len(in.Files) == 0
}
