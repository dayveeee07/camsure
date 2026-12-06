// SPDX-License-Identifier: GPL-2.0-or-later
#include "audio-converter.hpp"
#include <cstdio>
#include <stdexcept>
static void require(bool ok, const char *why) { if (!ok) throw std::runtime_error(why); }
static std::array<int16_t,480> tone(int block, double rate=48000) {
 std::array<int16_t,480> a{};
 for (int i=0;i<480;++i) a[i]=int16_t(std::lround(16000*std::sin(6.283185307179586*1000*(block*480+i)/rate)));
 return a;
}
int main() {
 camsure::AudioConverter exact, jitter;
 double difference=0; uint64_t count=0;
 for(int b=0;b<1000;++b) {
  auto a=tone(b), n=tone(b+1);
  auto reference=exact.convert(a,n,10000,false,false);
  auto noisy=jitter.convert(a,n,b%2 ? 9500 : 10500,false,false);
  require(reference.size()==noisy.size(),"jitter changed sample count");
  for(size_t i=0;i<reference.size();++i) difference=std::max(difference,std::abs(double(reference[i]-noisy[i])));
  count+=noisy.size();
 }
 require(difference==0 && count==480000,"500 us jitter altered PCM");
 for(int sign : {-1,1}) {
  camsure::AudioConverter drift;
  uint64_t output=0; const int64_t delta=10000+sign*2;
  const double rate=480000000.0/delta;
  for(int b=0;b<12000;++b) {
   auto a=tone(b,rate), n=tone(b+1,rate);
   auto result=drift.convert(a,n,delta,false,false); output+=result.size();
   require(result.size()>=479 && result.size()<=481,"unbounded conversion block");
   for(auto v:result) require(std::isfinite(v) && std::abs(v)<.5,"invalid PCM");
  }
  const double expected=12000.0*delta*.048;
  require(std::abs(double(output)-expected)<120,"drift error exceeded 2.5 ms over 120 seconds");
  require(std::abs(drift.input_step()-10000.0/delta)<.000001,"rate did not converge");
  std::printf("PASS drift=%d ppm: frames=%llu target=%.0f error=%.3f ms\n",sign*200,(unsigned long long)output,expected,(output-expected)/48);
  drift.reset(); require(drift.input_step()==1,"epoch reset retained drift");
 }
 camsure::AudioConverter muted;
 auto a=tone(0),b=tone(1);
 for(auto v:muted.convert(a,b,10000,true,false)) require(v==0,"mute leaked PCM");
 std::array<int16_t,480> dc{}; dc.fill(16384);
 auto muted_gap = camsure::AudioConverter::conceal_gap(dc, 960, true);
 require(muted_gap.size() == 960, "muted gap size");
 for (auto v : muted_gap) require(v == 0.0f, "muted gap leaked PCM");
 auto faded_gap = camsure::AudioConverter::conceal_gap(dc, 960, false);
 require(faded_gap.size() == 960 && faded_gap[0] == 0.5f && faded_gap[480 - 144 - 1] == 0.5f, "gap leading samples altered");
 require(faded_gap[479] == 0.0f && faded_gap[480] == 0.0f && faded_gap[480 - 72] < 0.5f && faded_gap[480 - 72] > 0.0f, "gap fade-out did not ramp smoothly to zero");
 camsure::AudioConverter recovery;
 recovery.arm_fade_in();
 auto faded_in = recovery.convert(dc, dc, 10000, false, false);
 require(faded_in.size() == 480 && faded_in[0] == 0.0f && faded_in[72] > 0.0f && faded_in[72] < 0.5f && faded_in[144] == 0.5f, "fade-in did not ramp cleanly");
 recovery.reset();
 auto un_faded = recovery.convert(dc, dc, 10000, false, false);
 require(un_faded[0] == 0.5f, "reset did not clear fade-in state");
 std::puts("PASS: exact clean-tone preservation under +/-500 us alternating PTS jitter; continuous phase, drift bounds, mute, reset, and smooth gap fade.");
}
