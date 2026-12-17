export interface User {
  id: string;
  name: string;
  handle: string;
  email: string;
  initials: string;
  title: string;
  enabled: boolean;
}

export interface WorkspaceMember {
  userId: string;
  role: string;
}

export interface ProjectMember {
  userId: string;
  role: string;
}

export interface StatusDef {
  id: string;
  name: string;
  color: string;
  category: string;
  order: number;
  archived: boolean;
}

export interface PriorityDef {
  id: string;
  name: string;
  order: number;
  archived: boolean;
}

export interface FieldOption {
  id: string;
  label: string;
  archived: boolean;
}

export interface CustomFieldDef {
  id: string;
  name: string;
  description: string;
  type: string;
  required: boolean;
  applicableTypeIds: string[];
  defaultValue: unknown;
  options: FieldOption[];
  archived: boolean;
  sourceField?: string | null;
  pattern?: string | null;
  groupIndex?: number;
  fallbackValue?: string | null;
}

export interface TransitionDef {
  fromStatusId: string;
  toStatusId: string;
  requiredFieldIds: string[];
}

export interface IssueTypeDef {
  id: string;
  name: string;
  color: string;
  initialStatusId: string;
  allowedChildTypeIds: string[];
  transitions: TransitionDef[];
  requiredOnCreate: string[];
  archived: boolean;
}

export interface LinkTypeDef {
  id: string;
  name: string;
  forwardLabel: string;
  inverseLabel: string;
  symmetric: boolean;
  archived: boolean;
}

export interface ProjectTemplate {
  id: string;
  name: string;
  description: string;
  statuses: StatusDef[];
  priorities: PriorityDef[];
  issueTypes: IssueTypeDef[];
  customFields: CustomFieldDef[];
  linkTypes: LinkTypeDef[];
}

export interface Workspace {
  id: string;
  name: string;
  slug: string;
  ownerId: string;
  members: WorkspaceMember[];
  templates: ProjectTemplate[];
}

export interface Project {
  id: string;
  slug?: string;
  workspaceId: string;
  key: string;
  name: string;
  description: string;
  isPrivate: boolean;
  members: ProjectMember[];
  statuses: StatusDef[];
  priorities: PriorityDef[];
  issueTypes: IssueTypeDef[];
  customFields: CustomFieldDef[];
  linkTypes: LinkTypeDef[];
  nextIssueNumber: number;
  defaultTypeId?: string | null;
  defaultPriorityId?: string | null;
  sortOrder?: number;
}

export interface HistoryEntry {
  id: string;
  actorId: string;
  timestamp: string;
  source: string;
  field: string;
  fieldLabel: string;
  oldValue?: string | null;
  newValue?: string | null;
  relatedIssueId?: string | null;
}

export interface Comment {
  id: string;
  authorId: string;
  text: string;
  createdAt: string;
  replyToId?: string | null;
}

export interface IssueLink {
  id: string;
  linkTypeId: string;
  sourceIssueId: string;
  targetIssueId: string;
  createdById: string;
  createdAt: string;
}

export interface ChecklistItem {
  id: string;
  text: string;
  done: boolean;
}

export interface Checklist {
  id: string;
  title: string;
  items: ChecklistItem[];
}

export interface Issue {
  id: string;
  key: string;
  projectId: string;
  workspaceId: string;
  title: string;
  description: string;
  typeId: string;
  statusId: string;
  priorityId: string;
  requesterId: string;
  authorId: string;
  assigneeId?: string | null;
  dueDate?: string | null;
  tags: string[];
  customFields: Record<string, unknown>;
  parentId?: string | null;
  checklists: Checklist[];
  comments: Comment[];
  history: HistoryEntry[];
  archived: boolean;
  cardColor?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface BoardCondition {
  field: string;
  operator: string;
  value: unknown;
}

export interface BoardDropAction {
  field: string;
  value: unknown;
}

export interface BoardColumn {
  id: string;
  title: string;
  value?: unknown;
  isEmptyColumn: boolean;
  matchMode?: 'all' | 'any';
  conditions: BoardCondition[];
  dropActions: BoardDropAction[];
}

export interface Board {
  id: string;
  projectId: string;
  name: string;
  groupBy: string;
  groupFieldId?: string | null;
  columns: BoardColumn[];
  sortBy: string;
  visibleFields: string[];
  manualOrder: Record<string, string[]>;
  filterMatchMode?: 'all' | 'any';
  filterConditions?: BoardCondition[];
  groupRegexSource?: string | null;
  groupRegexPattern?: string | null;
  groupRegexIndex?: number;
  sortOrder?: number;
}

export interface CanvasNode {
  id: string;
  kind: 'sticky' | 'section' | 'task' | 'restricted';
  x: number;
  y: number;
  width?: number | null;
  height?: number | null;
  text?: string | null;
  title?: string | null;
  linkedIssueId?: string | null;
  displayAsCard: boolean;
  issueId?: string | null;
  version: number;
}

export interface CanvasEdge {
  id: string;
  source: string;
  target: string;
  label: string;
  linkedTrackerLinkId?: string | null;
}

export interface Canvas {
  id: string;
  projectId: string;
  name: string;
  nodes: CanvasNode[];
  edges: CanvasEdge[];
  sortOrder?: number;
}

export interface NotificationView {
  id: string;
  type: string;
  accessible: boolean;
  issueId?: string | null;
  issueKey?: string | null;
  issueTitle: string;
  preview: string;
  actorName?: string | null;
  read: boolean;
  createdAt: string;
}

export interface TokenItem {
  id: string;
  name: string;
  channel: string;
  profile: string;
  subjectUserId: string;
  workspaceIds: string[];
  projectIds?: string[] | null;
  operations: string[];
  audience: string;
  createdAt: string;
  expiresAt: string;
  revoked: boolean;
  tokenValue: string;
}

export interface InvitationItem {
  id: string;
  workspaceId: string;
  email: string;
  role: string;
  token: string;
  status: 'pending' | 'accepted' | 'revoked';
  invitedById: string;
  expiresAt: string;
  createdAt: string;
}

export interface InvitationDetails {
  id: string;
  workspaceId: string;
  workspaceName: string;
  email: string;
  role: string;
  status: 'pending' | 'accepted' | 'revoked';
  invitedByName: string;
  expiresAt: string;
  createdAt: string;
  expired: boolean;
  emailMatches: boolean;
  currentUserEmail: string;
}

export interface MissingField {
  id: string;
  label: string;
  kind: 'system' | 'custom';
  inputType: 'select' | 'text';
  options: Array<{ value: string; label: string }>;
}

export interface AppStateSnapshot {
  currentUser: User;
  currentWorkspaceId: string;
  canAdminWorkspace: boolean;
  isWorkspaceOwner: boolean;
  users: User[];
  workspaces: Workspace[];
  allWorkspaces: Workspace[];
  projects: Project[];
  allProjects: Project[];
  issues: Issue[];
  links: IssueLink[];
  boards: Board[];
  canvases: Canvas[];
  notifications: NotificationView[];
  tokens: TokenItem[];
  invitations?: InvitationItem[];
}

export interface ApiActionResult<T = unknown> {
  replayed?: boolean;
  ok: boolean;
  status: number;
  data?: T;
  error?: string;
  missingFields?: MissingField[];
  state?: AppStateSnapshot;
}

export interface ToastItem {
  id: string;
  kind: 'info' | 'success' | 'warning' | 'error';
  title: string;
  detail?: string;
}
