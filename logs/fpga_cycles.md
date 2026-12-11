# Execution cycles

## fpga_test_sweep_20261208_230451_Y4YCbq

### denoising_cnn

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 129377 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 129935 |
| 16 | true | 0 | 100 | error |
| 16 | false | 1 | 100 | 130161 |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 126953 |
| 8 | true | 0 | 100 | 124903 |
| 8 | false | 1 | 100 | 130604 |
| 8 | false | 0 | 100 | 124911 |
| 4 | true | 1 | 100 | 187914 |
| 4 | true | 0 | 100 | 186465 |
| 4 | false | 1 | 100 | 187918 |
| 4 | false | 0 | 100 | 186469 |
| 2 | true | 1 | 100 | 315797 |
| 2 | true | 0 | 100 | 315009 |
| 2 | false | 1 | 100 | 316650 |
| 2 | false | 0 | 100 | 315011 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 564500 |
| 1 | false | 0 | 100 | 564500 |

### gan

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | error |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | error |
| 16 | true | 0 | 100 | error |
| 16 | false | 1 | 100 | error |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 335336 |
| 8 | true | 0 | 100 | 335328 |
| 8 | false | 1 | 100 | 335340 |
| 8 | false | 0 | 100 | 335328 |
| 4 | true | 1 | 100 | 670608 |
| 4 | true | 0 | 100 | 670600 |
| 4 | false | 1 | 100 | 670608 |
| 4 | false | 0 | 100 | 670600 |
| 2 | true | 1 | 100 | 1341144 |
| 2 | true | 0 | 100 | 1341144 |
| 2 | false | 1 | 100 | 1341152 |
| 2 | false | 0 | 100 | 1341144 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 2682196 |
| 1 | false | 0 | 100 | 2682196 |

### mlp

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 17234 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 30477 |
| 16 | true | 0 | 100 | 30449 |
| 16 | false | 1 | 100 | 30481 |
| 16 | false | 0 | 100 | 30449 |
| 8 | true | 1 | 100 | 60851 |
| 8 | true | 0 | 100 | 60843 |
| 8 | false | 1 | 100 | 60855 |
| 8 | false | 0 | 100 | 60843 |
| 4 | true | 1 | 100 | 121509 |
| 4 | true | 0 | 100 | 121501 |
| 4 | false | 1 | 100 | 121509 |
| 4 | false | 0 | 100 | 121501 |
| 2 | true | 1 | 100 | 242817 |
| 2 | true | 0 | 100 | 242817 |
| 2 | false | 1 | 100 | 242825 |
| 2 | false | 0 | 100 | 242817 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 485543 |
| 1 | false | 0 | 100 | 485543 |

### mnist

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 169991 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 305873 |
| 16 | true | 0 | 100 | 294213 |
| 16 | false | 1 | 100 | 331682 |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 589029 |
| 8 | true | 0 | 100 | 587544 |
| 8 | false | 1 | 100 | 608196 |
| 8 | false | 0 | 100 | 587548 |
| 4 | true | 1 | 100 | 1174086 |
| 4 | true | 0 | 100 | 1174003 |
| 4 | false | 1 | 100 | 1174314 |
| 4 | false | 0 | 100 | 1174007 |
| 2 | true | 1 | 100 | 2346868 |
| 2 | true | 0 | 100 | 2346865 |
| 2 | false | 1 | 100 | 2351706 |
| 2 | false | 0 | 100 | 2346869 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 4701003 |
| 1 | false | 0 | 100 | 4701003 |

### simple_mnist

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 19307 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | 19305 |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 17930 |
| 16 | true | 0 | 100 | 17832 |
| 16 | false | 1 | 100 | 17955 |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 28738 |
| 8 | true | 0 | 100 | 28706 |
| 8 | false | 1 | 100 | 28743 |
| 8 | false | 0 | 100 | 28706 |
| 4 | true | 1 | 100 | 44900 |
| 4 | true | 0 | 100 | 44840 |
| 4 | false | 1 | 100 | 44902 |
| 4 | false | 0 | 100 | 44842 |
| 2 | true | 1 | 100 | 78515 |
| 2 | true | 0 | 100 | 78514 |
| 2 | false | 1 | 100 | 78531 |
| 2 | false | 0 | 100 | 78515 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 156863 |
| 1 | false | 0 | 100 | 156863 |

### small_resnet

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | error |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 607345 |
| 16 | true | 0 | 100 | 598966 |
| 16 | false | 1 | 100 | error |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 1187111 |
| 8 | true | 0 | 100 | 1186604 |
| 8 | false | 1 | 100 | 1196464 |
| 8 | false | 0 | 100 | 1186616 |
| 4 | true | 1 | 100 | 2365109 |
| 4 | true | 0 | 100 | 2364274 |
| 4 | false | 1 | 100 | 2365121 |
| 4 | false | 0 | 100 | 2364286 |
| 2 | true | 1 | 100 | 4720097 |
| 2 | true | 0 | 100 | 4720080 |
| 2 | false | 1 | 100 | 4724280 |
| 2 | false | 0 | 100 | 4720086 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 9430045 |
| 1 | false | 0 | 100 | 9430045 |

## fpga_test_sweep_20261209_115451_eMsX4V

### housing_mlp

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | 183 |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 194 |
| 16 | true | 0 | 100 | 177 |
| 16 | false | 1 | 100 | 197 |
| 16 | false | 0 | 100 | 177 |
| 8 | true | 1 | 100 | 285 |
| 8 | true | 0 | 100 | 279 |
| 8 | false | 1 | 100 | 288 |
| 8 | false | 0 | 100 | 279 |
| 4 | true | 1 | 100 | 489 |
| 4 | true | 0 | 100 | 483 |
| 4 | false | 1 | 100 | 489 |
| 4 | false | 0 | 100 | 483 |
| 2 | true | 1 | 100 | 891 |
| 2 | true | 0 | 100 | 891 |
| 2 | false | 1 | 100 | 897 |
| 2 | false | 0 | 100 | 891 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 1680 |
| 1 | false | 0 | 100 | 1680 |

### sms_cnn

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 32 | true | 1 | 100 | error |
| 32 | true | 0 | 100 | error |
| 32 | false | 1 | 100 | error |
| 32 | false | 0 | 100 | error |
| 16 | true | 1 | 100 | 109496 |
| 16 | true | 0 | 100 | 108147 |
| 16 | false | 1 | 100 | 110278 |
| 16 | false | 0 | 100 | error |
| 8 | true | 1 | 100 | 113034 |
| 8 | true | 0 | 100 | 111540 |
| 8 | false | 1 | 100 | 113061 |
| 8 | false | 0 | 100 | 111548 |
| 4 | true | 1 | 100 | 222069 |
| 4 | true | 0 | 100 | 220737 |
| 4 | false | 1 | 100 | 222073 |
| 4 | false | 0 | 100 | 220741 |
| 2 | true | 1 | 100 | 439457 |
| 2 | true | 0 | 100 | 439453 |
| 2 | false | 1 | 100 | 442109 |
| 2 | false | 0 | 100 | 439457 |
| 1 | true | 1 | 0 | skipped |
| 1 | true | 0 | 0 | skipped |
| 1 | false | 1 | 100 | 857624 |
| 1 | false | 0 | 100 | 857624 |
