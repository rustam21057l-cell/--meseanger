create table if not exists public.channels (
  id uuid primary key default gen_random_uuid(),
  owner_id uuid not null references auth.users(id) on delete cascade,
  title text not null check (char_length(title) between 2 and 64),
  username text not null unique check (username ~ '^[a-zA-Z0-9_]{3,32}$'),
  description text not null default '' check (char_length(description) <= 500),
  is_public boolean not null default true,
  created_at timestamptz not null default now()
);
create table if not exists public.channel_members (
  channel_id uuid not null references public.channels(id) on delete cascade,
  user_id uuid not null references auth.users(id) on delete cascade,
  role text not null default 'subscriber' check (role in ('owner','admin','subscriber')),
  joined_at timestamptz not null default now(),
  primary key (channel_id,user_id)
);
create table if not exists public.channel_posts (
  id uuid primary key default gen_random_uuid(),
  channel_id uuid not null references public.channels(id) on delete cascade,
  author_id uuid not null references auth.users(id) on delete cascade,
  body text not null check (char_length(body) between 1 and 5000),
  created_at timestamptz not null default now(),
  edited_at timestamptz
);
create index if not exists channel_posts_channel_created_idx on public.channel_posts(channel_id,created_at desc);
create index if not exists channel_members_user_idx on public.channel_members(user_id,joined_at desc);
create table if not exists public.user_settings (
  user_id uuid primary key references auth.users(id) on delete cascade,
  theme text not null default 'dark' check (theme in ('dark','light','system')),
  accent text not null default 'blue' check (accent in ('blue','purple','green','orange','pink')),
  compact_mode boolean not null default false,
  notifications_enabled boolean not null default true,
  enter_to_send boolean not null default true,
  read_receipts boolean not null default true,
  show_online boolean not null default true,
  updated_at timestamptz not null default now()
);
create table if not exists public.conversation_preferences (
  user_id uuid not null references auth.users(id) on delete cascade,
  conversation_id uuid not null references public.conversations(id) on delete cascade,
  is_pinned boolean not null default false,
  is_muted boolean not null default false,
  is_archived boolean not null default false,
  folder text not null default 'all' check (char_length(folder) between 1 and 32),
  updated_at timestamptz not null default now(),
  primary key (user_id,conversation_id)
);
create table if not exists public.user_favorites (
  user_id uuid not null references auth.users(id) on delete cascade,
  message_id uuid not null references public.messages(id) on delete cascade,
  created_at timestamptz not null default now(),
  primary key (user_id,message_id)
);
alter table public.channels enable row level security;
alter table public.channel_members enable row level security;
alter table public.channel_posts enable row level security;
alter table public.user_settings enable row level security;
alter table public.conversation_preferences enable row level security;
alter table public.user_favorites enable row level security;
drop policy if exists channels_read_public_or_member on public.channels;
create policy channels_read_public_or_member on public.channels for select to authenticated using (is_public or owner_id = (select auth.uid()) or exists (select 1 from public.channel_members cm where cm.channel_id = id and cm.user_id = (select auth.uid())));
drop policy if exists channels_create_owner on public.channels;
create policy channels_create_owner on public.channels for insert to authenticated with check (owner_id = (select auth.uid()));
drop policy if exists channels_update_owner on public.channels;
create policy channels_update_owner on public.channels for update to authenticated using (owner_id = (select auth.uid())) with check (owner_id = (select auth.uid()));
drop policy if exists channels_delete_owner on public.channels;
create policy channels_delete_owner on public.channels for delete to authenticated using (owner_id = (select auth.uid()));
drop policy if exists channel_members_read_self_or_owner on public.channel_members;
create policy channel_members_read_self_or_owner on public.channel_members for select to authenticated using (user_id = (select auth.uid()) or exists (select 1 from public.channels c where c.id = channel_id and c.owner_id = (select auth.uid())));
drop policy if exists channel_members_join_public on public.channel_members;
create policy channel_members_join_public on public.channel_members for insert to authenticated with check ((user_id = (select auth.uid()) and role = 'subscriber' and exists (select 1 from public.channels c where c.id = channel_id and c.is_public = true)) or (user_id = (select auth.uid()) and role = 'owner' and exists (select 1 from public.channels c where c.id = channel_id and c.owner_id = (select auth.uid())));
drop policy if exists channel_members_leave_or_owner_remove on public.channel_members;
create policy channel_members_leave_or_owner_remove on public.channel_members for delete to authenticated using ((user_id = (select auth.uid()) and role <> 'owner') or exists (select 1 from public.channels c where c.id = channel_id and c.owner_id = (select auth.uid())));
drop policy if exists channel_posts_read_public_or_member on public.channel_posts;
create policy channel_posts_read_public_or_member on public.channel_posts for select to authenticated using (exists (select 1 from public.channels c where c.id = channel_id and c.is_public = true) or exists (select 1 from public.channel_members cm where cm.channel_id = channel_posts.channel_id and cm.user_id = (select auth.uid())));
drop policy if exists channel_posts_create_admin on public.channel_posts;
create policy channel_posts_create_admin on public.channel_posts for insert to authenticated with check (author_id = (select auth.uid()) and exists (select 1 from public.channel_members cm where cm.channel_id = channel_posts.channel_id and cm.user_id = (select auth.uid()) and cm.role in ('owner','admin')));
drop policy if exists channel_posts_edit_author_or_owner on public.channel_posts;
create policy channel_posts_edit_author_or_owner on public.channel_posts for update to authenticated using (author_id = (select auth.uid()) or exists (select 1 from public.channel_members cm where cm.channel_id = channel_posts.channel_id and cm.user_id = (select auth.uid()) and cm.role in ('owner','admin'))) with check (author_id = (select auth.uid()) or exists (select 1 from public.channel_members cm where cm.channel_id = channel_posts.channel_id and cm.user_id = (select auth.uid()) and cm.role in ('owner','admin')));
drop policy if exists channel_posts_delete_author_or_owner on public.channel_posts;
create policy channel_posts_delete_author_or_owner on public.channel_posts for delete to authenticated using (author_id = (select auth.uid()) or exists (select 1 from public.channel_members cm where cm.channel_id = channel_posts.channel_id and cm.user_id = (select auth.uid()) and cm.role in ('owner','admin')));
drop policy if exists user_settings_own_all on public.user_settings;
create policy user_settings_own_all on public.user_settings for all to authenticated using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));
drop policy if exists conversation_preferences_own_all on public.conversation_preferences;
create policy conversation_preferences_own_all on public.conversation_preferences for all to authenticated using (user_id = (select auth.uid()) and private.is_conversation_member(conversation_id)) with check (user_id = (select auth.uid()) and private.is_conversation_member(conversation_id));
drop policy if exists user_favorites_own_all on public.user_favorites;
create policy user_favorites_own_all on public.user_favorites for all to authenticated using (user_id = (select auth.uid()) and exists (select 1 from public.messages m where m.id = message_id and private.is_conversation_member(m.conversation_id))) with check (user_id = (select auth.uid()) and exists (select 1 from public.messages m where m.id = message_id and private.is_conversation_member(m.conversation_id)));
grant select, insert, update, delete on public.channels, public.channel_members, public.channel_posts, public.user_settings, public.conversation_preferences, public.user_favorites to authenticated;
