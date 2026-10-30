## ModelTopTest Statistics
Compared the execution cycle count reported i the ModelTopTest simulation

## SIMPLE_MNIST Benchmarks
| Name | Commit                                   | Date  | P1     | P2    | P4    | P8    | P16   | P32   |
|------------------|------------------------------------------|-------|--------|-------|-------|-------|-------|-------|
| Buffer overlap| | 30/10| 156862| 78514| 44841| 29384 | 18510| 18478 |
| Buffer read opt.| 1dc9a6b2508b2901ba8cb5c079d057ad411dd9a6| 29/10| 156862| 85764| 51766| 34784 | 23910| 23878 |
| Buffer Merge | 8b470b039754dc7e07bda4b3138b0cfacdd7218f | 29/10 | 156862 | 91172 | 57174 | 40192 | 29318 | 29286 |
| Baseline | b508d0735c0f2f6e99a7cb3b538643ab9d5f8574 | 27/10 | 156862 | 78454 | 44963 | 28061 | 14221 | 12645 |

## MNIST Benchmarks
| Commit                                   | Date  | P1     | P2    | P4    | P8    | P16   | P32   |
|------------------------------------------|-------|---------|---------|---------|--------|--------|--------| 
| bcbd3c8cccfd0b45aff57870a0cbed5060ff6f09 | 26/10 | 4701000 | 2346486 | 1173628 | 589249 | 296930 | 151003 | 
                                                      