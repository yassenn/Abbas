#pragma once

#include <string>

// Phonemes for the NeuTTS Darija voice: espeak-ng's "ar" voice, called and post-processed the
// way the Python "phonemizer" package does it (the model was trained on that exact output),
// after the Darija text preparation (Arabic punctuation to Latin, short-vowel marks removed).
namespace alal_tts {

// The text preparation and the punctuation handling, without espeak. Pure: testable anywhere.
std::string prepare_text(const std::string & utf8);
// Cleans one raw espeak result ("_" between phonemes, "(en)" language flags) into words.
std::string clean_espeak_line(const std::string & raw);

// Loads the espeak-ng data folder (the one holding phondata and ar_dict). 0 on success.
int  phonemes_init(const char * data_dir);
bool phonemes_ready();
// IPA for one sentence, punctuation kept. Empty when espeak is not loaded.
std::string phonemize(const std::string & utf8);

} // namespace alal_tts
