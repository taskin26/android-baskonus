const EMOJI = /^(?:\p{Extended_Pictographic}|\p{Emoji_Modifier}|\p{Regional_Indicator}|\u200d|\ufe0f)+$/u;

module.exports = {
  isEmoji: (value) => typeof value === 'string' && value.length <= 16 && EMOJI.test(value),
  /** Kod adı: kullanıcının seçtiği emoji adının önünde görünür. */
  displayName: (user) => (user.emoji ? `${user.emoji} ${user.name}` : user.name)
};
