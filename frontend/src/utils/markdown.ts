function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function sanitizeUrl(raw: string, allowRelative = true): string | null {
  const url = raw.trim();
  if (!url) return null;
  if (allowRelative && (url.startsWith('/') && !url.startsWith('//'))) {
    return url;
  }
  try {
    const parsed = new URL(url);
    if (parsed.protocol === 'http:' || parsed.protocol === 'https:' || parsed.protocol === 'mailto:') {
      return url;
    }
  } catch {
    return null;
  }
  return null;
}

function sanitizeImageUrl(raw: string): string | null {
  const url = raw.trim();
  if (!url) return null;
  if (url.startsWith('/api/ui/attachments/') || (url.startsWith('/') && !url.startsWith('//'))) {
    return url;
  }
  try {
    const parsed = new URL(url);
    if (parsed.protocol === 'http:' || parsed.protocol === 'https:') {
      return url;
    }
  } catch {
    return null;
  }
  return null;
}

function renderInline(raw: string): string {
  const placeholders: string[] = [];
  const stash = (html: string): string => {
    const idx = placeholders.push(html) - 1;
    return `\u0000MD${idx}\u0000`;
  };

  let text = escapeHtml(raw);

  // Inline code: `code`
  text = text.replace(/`([^`\n]+)`/g, (_m, code) => stash(`<code>${code}</code>`));

  // Images: ![alt](url)
  text = text.replace(/!\[([^\]]*)\]\(([^)\s]+(?:\s+&quot;[^&]*&quot;)?)\)/g, (_m, alt, rawTarget) => {
    const urlPart = rawTarget.split(/\s+/)[0].replace(/&amp;/g, '&');
    const safe = sanitizeImageUrl(urlPart);
    if (!safe) return `![${alt}](${rawTarget})`;
    return stash(`<img src="${escapeHtml(safe)}" alt="${alt}" class="md-img" loading="lazy" />`);
  });

  // Links: [label](url)
  text = text.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (_m, label, rawUrl) => {
    const safe = sanitizeUrl(rawUrl.replace(/&amp;/g, '&'));
    if (!safe) return `[${label}](${rawUrl})`;
    const isExternal = /^https?:\/\//i.test(safe);
    const attrs = isExternal ? ' target="_blank" rel="noopener noreferrer"' : '';
    return stash(`<a href="${escapeHtml(safe)}"${attrs}>${label}</a>`);
  });

  // Bare URLs: https://... or http://...
  text = text.replace(/(^|[\s(])(https?:\/\/[^\s<)]+)/g, (_m, prefix, rawUrl) => {
    const clean = rawUrl.replace(/[.,;:!?]+$/, '');
    const trailing = rawUrl.slice(clean.length);
    const safe = sanitizeUrl(clean.replace(/&amp;/g, '&'), false);
    if (!safe) return `${prefix}${rawUrl}`;
    return `${prefix}${stash(`<a href="${escapeHtml(safe)}" target="_blank" rel="noopener noreferrer">${escapeHtml(safe)}</a>`)}${trailing}`;
  });

  // Bold + italic: ***text***
  text = text.replace(/\*\*\*([^\n*]+)\*\*\*/g, '<strong><em>$1</em></strong>');
  // Bold: **text** or __text__
  text = text.replace(/\*\*([^\n]+?)\*\*/g, '<strong>$1</strong>');
  text = text.replace(/(^|[^\w])__([^\n_]+?)__(?=[^\w]|$)/g, '$1<strong>$2</strong>');
  // Strikethrough: ~~text~~
  text = text.replace(/~~([^\n~]+?)~~/g, '<del>$1</del>');
  // Italic: *text* or _text_
  text = text.replace(/\*([^\n*]+?)\*/g, '<em>$1</em>');
  text = text.replace(/(^|[^\w])_([^\n_]+?)_(?=[^\w]|$)/g, '$1<em>$2</em>');

  // @mentions
  text = text.replace(/(^|[^\p{L}\p{N}_.+@-])(@[\p{L}\p{N}_.-]+)/gu, '$1<span class="md-mention">$2</span>');

  return text.replace(/\u0000MD(\d+)\u0000/g, (_m, idx) => placeholders[Number(idx)] ?? '');
}

function isTableSeparator(line: string): boolean {
  const trimmed = line.trim();
  if (!trimmed.includes('|')) return false;
  const cells = trimmed.replace(/^\||\|$/g, '').split('|');
  return cells.length >= 1 && cells.every((c) => /^\s*:?-{3,}:?\s*$/.test(c));
}

function splitTableRow(line: string): string[] {
  return line.trim().replace(/^\||\|$/g, '').split('|').map((c) => c.trim());
}

export function renderMarkdown(source: string): string {
  if (!source) return '';
  const lines = source.replace(/\r\n?/g, '\n').split('\n');
  const out: string[] = [];
  let i = 0;

  while (i < lines.length) {
    const line = lines[i];

    // Blank line
    if (/^\s*$/.test(line)) {
      i++;
      continue;
    }

    // Fenced code block
    const fence = line.match(/^```([\w+-]*)\s*$/);
    if (fence) {
      const lang = fence[1] ? ` class="language-${escapeHtml(fence[1])}"` : '';
      const codeLines: string[] = [];
      i++;
      while (i < lines.length && !/^```\s*$/.test(lines[i])) {
        codeLines.push(lines[i]);
        i++;
      }
      if (i < lines.length) i++;
      out.push(`<pre class="md-pre"><code${lang}>${escapeHtml(codeLines.join('\n'))}</code></pre>`);
      continue;
    }

    // Horizontal rule
    if (/^\s*(?:---+|\*\*\*+|___+)\s*$/.test(line)) {
      out.push('<hr class="md-hr" />');
      i++;
      continue;
    }

    // Heading
    const heading = line.match(/^(#{1,6})\s+(.+?)\s*#*$/);
    if (heading) {
      const level = heading[1].length;
      out.push(`<h${level} class="md-h md-h${level}">${renderInline(heading[2])}</h${level}>`);
      i++;
      continue;
    }

    // Table
    if (line.includes('|') && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
      const headers = splitTableRow(line);
      i += 2;
      const rows: string[][] = [];
      while (i < lines.length && lines[i].includes('|') && !/^\s*$/.test(lines[i])) {
        rows.push(splitTableRow(lines[i]));
        i++;
      }
      const thead = `<thead><tr>${headers.map((h) => `<th>${renderInline(h)}</th>`).join('')}</tr></thead>`;
      const tbody = rows.length
        ? `<tbody>${rows.map((r) => `<tr>${headers.map((_h, idx) => `<td>${renderInline(r[idx] ?? '')}</td>`).join('')}</tr>`).join('')}</tbody>`
        : '';
      out.push(`<div class="md-table-wrap"><table class="md-table">${thead}${tbody}</table></div>`);
      continue;
    }

    // Blockquote
    if (/^\s*>\s?/.test(line)) {
      const quoteLines: string[] = [];
      while (i < lines.length && /^\s*>\s?/.test(lines[i])) {
        quoteLines.push(lines[i].replace(/^\s*>\s?/, ''));
        i++;
      }
      out.push(`<blockquote class="md-quote">${renderMarkdown(quoteLines.join('\n'))}</blockquote>`);
      continue;
    }

    // Unordered or task list
    if (/^\s*[-*+]\s+/.test(line)) {
      const items: string[] = [];
      while (i < lines.length && /^\s*[-*+]\s+/.test(lines[i])) {
        const content = lines[i].replace(/^\s*[-*+]\s+/, '');
        const task = content.match(/^\[( |x|X)\]\s+(.*)$/);
        if (task) {
          const checked = task[1].toLowerCase() === 'x';
          items.push(`<li class="md-task-item"><input type="checkbox" disabled ${checked ? 'checked' : ''} /><span>${renderInline(task[2])}</span></li>`);
        } else {
          items.push(`<li>${renderInline(content)}</li>`);
        }
        i++;
      }
      out.push(`<ul class="md-list">${items.join('')}</ul>`);
      continue;
    }

    // Ordered list
    if (/^\s*\d+\.\s+/.test(line)) {
      const items: string[] = [];
      while (i < lines.length && /^\s*\d+\.\s+/.test(lines[i])) {
        items.push(`<li>${renderInline(lines[i].replace(/^\s*\d+\.\s+/, ''))}</li>`);
        i++;
      }
      out.push(`<ol class="md-list">${items.join('')}</ol>`);
      continue;
    }

    // Paragraph (consume until blank line or block starter)
    const paraLines: string[] = [];
    while (
      i < lines.length &&
      !/^\s*$/.test(lines[i]) &&
      !/^```/.test(lines[i]) &&
      !/^(#{1,6})\s+/.test(lines[i]) &&
      !/^\s*(?:---+|\*\*\*+|___+)\s*$/.test(lines[i]) &&
      !/^\s*>\s?/.test(lines[i]) &&
      !/^\s*[-*+]\s+/.test(lines[i]) &&
      !/^\s*\d+\.\s+/.test(lines[i]) &&
      !(lines[i].includes('|') && i + 1 < lines.length && isTableSeparator(lines[i + 1]))
    ) {
      paraLines.push(lines[i]);
      i++;
    }
    out.push(`<p class="md-p">${paraLines.map((l) => renderInline(l)).join('<br />')}</p>`);
  }

  return out.join('');
}
