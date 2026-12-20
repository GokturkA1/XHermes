export type TokenType =
  | 'comment'
  | 'string'
  | 'number'
  | 'keyword'
  | 'builtin'
  | 'function'
  | 'property'
  | 'operator'
  | 'plain';

export interface HighlightToken {
  type: TokenType;
  value: string;
}

export const TOKEN_COLORS: Record<TokenType, string> = {
  comment: '#A39EB5',
  string: '#98F5B1',
  number: '#FFCB8B',
  keyword: '#E0C3FF',
  builtin: '#7CE0FF',
  function: '#8AC4FF',
  property: '#FFB4C8',
  operator: '#E5DFEC',
  plain: '#F5F0FA',
};

const KEYWORDS = new Set([
  'async', 'await', 'break', 'case', 'catch', 'class', 'const', 'continue',
  'debugger', 'default', 'delete', 'do', 'else', 'export', 'extends', 'false',
  'finally', 'for', 'from', 'function', 'if', 'import', 'in', 'instanceof',
  'let', 'new', 'null', 'of', 'return', 'static', 'super', 'switch', 'this',
  'throw', 'true', 'try', 'typeof', 'undefined', 'var', 'void', 'while', 'with',
  'yield',
]);

const REGEX_PRECEDING_KEYWORDS = new Set([
  'return', 'throw', 'case', 'in', 'instanceof', 'typeof', 'void', 'delete', 'new', 'yield', 'await', 'else', 'do',
]);

const BUILTINS = new Set([
  'Array', 'ArrayBuffer', 'BigInt', 'Boolean', 'DataView', 'Date', 'Error',
  'Float32Array', 'Float64Array', 'Function', 'HermesInternal', 'Int32Array',
  'JSON', 'Java', 'Map', 'Math', 'NativeModules', 'Number', 'Object', 'Promise',
  'Proxy', 'Reflect', 'RegExp', 'Set', 'String', 'Symbol', 'Uint8Array',
  '__XHermes', 'clearInterval', 'clearTimeout', 'console', 'exports', 'fetch',
  'global', 'globalThis', 'module', 'require', 'setInterval', 'setTimeout',
  'window',
]);

const isIdentStart = (ch: string) => /[A-Za-z_$]/.test(ch);
const isIdentPart = (ch: string) => /[A-Za-z0-9_$]/.test(ch);
const isDigit = (ch: string) => ch >= '0' && ch <= '9';

export function tokenizeJavaScript(code: string): HighlightToken[] {
  const tokens: HighlightToken[] = [];
  const len = code.length;
  let i = 0;
  let canStartRegex = true;

  const push = (type: TokenType, value: string) => {
    if (!value) return;
    const prev = tokens[tokens.length - 1];
    if (prev && prev.type === type) {
      prev.value += value;
    } else {
      tokens.push({ type, value });
    }
  };

  while (i < len) {
    const ch = code[i];
    const next = i + 1 < len ? code[i + 1] : '';

    // Single-line comment
    if (ch === '/' && next === '/') {
      const start = i;
      i += 2;
      while (i < len && code[i] !== '\n') i++;
      push('comment', code.slice(start, i));
      continue;
    }

    // Multi-line comment
    if (ch === '/' && next === '*') {
      const start = i;
      i += 2;
      while (i < len && !(code[i] === '*' && code[i + 1] === '/')) i++;
      if (i < len) i += 2;
      push('comment', code.slice(start, i));
      continue;
    }

    // Regex literal (prevents quotes inside /.../ from corrupting string tokenization)
    if (ch === '/' && canStartRegex && next !== '/' && next !== '*' && next !== '\n' && next !== '') {
      let j = i + 1;
      let inClass = false;
      let closed = false;
      while (j < len && code[j] !== '\n') {
        if (code[j] === '\\') {
          j += 2;
          continue;
        }
        if (code[j] === '[') {
          inClass = true;
        } else if (code[j] === ']') {
          inClass = false;
        } else if (code[j] === '/' && !inClass) {
          j++;
          while (j < len && /[dgimsuvy]/.test(code[j])) j++;
          closed = true;
          break;
        }
        j++;
      }
      if (closed) {
        push('string', code.slice(i, j));
        i = j;
        canStartRegex = false;
        continue;
      }
    }

    // Strings & template literals
    if (ch === '"' || ch === "'" || ch === '`') {
      const quote = ch;
      const start = i;
      i++;
      while (i < len) {
        if (code[i] === '\\') {
          i += 2;
          continue;
        }
        if (code[i] === quote) {
          i++;
          break;
        }
        i++;
      }
      push('string', code.slice(start, i));
      canStartRegex = false;
      continue;
    }

    // Numbers (hex, decimals, signed scientific notation like 1e-5 / 1E+5)
    if (isDigit(ch) || (ch === '.' && isDigit(next))) {
      const start = i;
      if (ch === '0' && (next === 'x' || next === 'X')) {
        i += 2;
        while (i < len && /[0-9a-fA-F_]/.test(code[i])) i++;
      } else {
        while (i < len) {
          const c = code[i];
          if (/[0-9._]/.test(c)) {
            i++;
          } else if (c === 'e' || c === 'E') {
            i++;
            if (i < len && (code[i] === '+' || code[i] === '-')) i++;
          } else {
            break;
          }
        }
      }
      push('number', code.slice(start, i));
      canStartRegex = false;
      continue;
    }

    // Identifiers / Keywords / Builtins / Functions / Properties
    if (isIdentStart(ch)) {
      const start = i;
      const prevChar = start > 0 ? code[start - 1] : '';
      i++;
      while (i < len && isIdentPart(code[i])) i++;
      const word = code.slice(start, i);

      let lookahead = i;
      while (lookahead < len && (code[lookahead] === ' ' || code[lookahead] === '\t')) {
        lookahead++;
      }
      const isCall = code[lookahead] === '(';

      if (KEYWORDS.has(word)) {
        push('keyword', word);
        canStartRegex = REGEX_PRECEDING_KEYWORDS.has(word);
      } else if (BUILTINS.has(word)) {
        push('builtin', word);
        canStartRegex = false;
      } else if (isCall) {
        push('function', word);
        canStartRegex = false;
      } else if (prevChar === '.') {
        push('property', word);
        canStartRegex = false;
      } else {
        push('plain', word);
        canStartRegex = false;
      }
      continue;
    }

    // Operators & punctuation
    if ('{}()[].,:;+-*/%=!<>&|^~?'.includes(ch)) {
      push('operator', ch);
      canStartRegex = '([{,;:=!?&|+-*%^~<>'.includes(ch);
      i++;
      continue;
    }

    // Whitespace & other characters
    const start = i;
    i++;
    while (
      i < len &&
      !isIdentStart(code[i]) &&
      !isDigit(code[i]) &&
      !'/"\'`{}()[].,:;+-*/%=!<>&|^~?'.includes(code[i])
    ) {
      i++;
    }
    push('plain', code.slice(start, i));
  }

  return tokens;
}
