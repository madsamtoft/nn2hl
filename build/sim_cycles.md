# Execution cycles

## test_model_sweep_20261128_213908_KPgZom

### denoising_cnn_int8

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | false | 0 | 1 | 564498 |
| 1 | false | 1 | 1 | 564498 |
| 1 | true | 0 | 0 | skipped |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 315009 |
| 2 | false | 1 | 1 | 316648 |
| 2 | true | 0 | 1 | 315007 |
| 2 | true | 1 | 1 | 315795 |
| 4 | false | 0 | 1 | 186467 |
| 4 | false | 1 | 1 | 187916 |
| 4 | true | 0 | 1 | 186463 |
| 4 | true | 1 | 1 | 187912 |
| 8 | false | 0 | 1 | 124909 |
| 8 | false | 1 | 1 | 130602 |
| 8 | true | 0 | 1 | 124901 |
| 8 | true | 1 | 1 | 126951 |
| 16 | false | 0 | 1 | 123957 |
| 16 | false | 1 | 1 | 130159 |
| 16 | true | 0 | 1 | 123957 |
| 16 | true | 1 | 1 | 129933 |
| 32 | false | 0 | 1 | 123473 |
| 32 | false | 1 | 1 | 125759 |
| 32 | true | 0 | 1 | 123481 |
| 32 | true | 1 | 1 | 129375 |

### gan_generator_int8

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | false | 0 | 1 | 2682192 |
| 1 | false | 1 | 1 | 2682192 |
| 1 | true | 0 | 0 | skipped |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 1341140 |
| 2 | false | 1 | 1 | 1341148 |
| 2 | true | 0 | 1 | 1341140 |
| 2 | true | 1 | 1 | 1341140 |
| 4 | false | 0 | 1 | 670596 |
| 4 | false | 1 | 1 | 670604 |
| 4 | true | 0 | 1 | 670596 |
| 4 | true | 1 | 1 | 670604 |
| 8 | false | 0 | 1 | 335324 |
| 8 | false | 1 | 1 | 335336 |
| 8 | true | 0 | 1 | 335324 |
| 8 | true | 1 | 1 | 335332 |
| 16 | false | 0 | 1 | 167688 |
| 16 | false | 1 | 1 | 167720 |
| 16 | true | 0 | 1 | 167688 |
| 16 | true | 1 | 1 | 167716 |
| 32 | false | 0 | 1 | 85296 |
| 32 | false | 1 | 1 | 95820 |
| 32 | true | 0 | 1 | 85296 |
| 32 | true | 1 | 1 | 95820 |

### mlp_int8

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | false | 0 | 1 | 485540 |
| 1 | false | 1 | 1 | 485540 |
| 1 | true | 0 | 0 | skipped |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 242814 |
| 2 | false | 1 | 1 | 242822 |
| 2 | true | 0 | 1 | 242814 |
| 2 | true | 1 | 1 | 242814 |
| 4 | false | 0 | 1 | 121498 |
| 4 | false | 1 | 1 | 121506 |
| 4 | true | 0 | 1 | 121498 |
| 4 | true | 1 | 1 | 121506 |
| 8 | false | 0 | 1 | 60840 |
| 8 | false | 1 | 1 | 60852 |
| 8 | true | 0 | 1 | 60840 |
| 8 | true | 1 | 1 | 60848 |
| 16 | false | 0 | 1 | 30446 |
| 16 | false | 1 | 1 | 30478 |
| 16 | true | 0 | 1 | 30446 |
| 16 | true | 1 | 1 | 30474 |
| 32 | false | 0 | 1 | 15314 |
| 32 | false | 1 | 1 | 17231 |
| 32 | true | 0 | 1 | 15314 |
| 32 | true | 1 | 1 | 17231 |

### mnist_int8

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | false | 0 | 1 | 4701000 |
| 1 | false | 1 | 1 | 4701000 |
| 1 | true | 0 | 0 | skipped |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 2346866 |
| 2 | false | 1 | 1 | 2351703 |
| 2 | true | 0 | 1 | 2346862 |
| 2 | true | 1 | 1 | 2346865 |
| 4 | false | 0 | 1 | 1174004 |
| 4 | false | 1 | 1 | 1174311 |
| 4 | true | 0 | 1 | 1174000 |
| 4 | true | 1 | 1 | 1174083 |
| 8 | false | 0 | 1 | 587545 |
| 8 | false | 1 | 1 | 606980 |
| 8 | true | 0 | 1 | 587541 |
| 8 | true | 1 | 1 | 587813 |
| 16 | false | 0 | 1 | 305161 |
| 16 | false | 1 | 1 | 331679 |
| 16 | true | 0 | 1 | 294210 |
| 16 | true | 1 | 1 | 305870 |
| 32 | false | 0 | 1 | 153223 |
| 32 | false | 1 | 1 | 170058 |
| 32 | true | 0 | 1 | 153153 |
| 32 | true | 1 | 1 | 169988 |

### simple_mnist_int8

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | false | 0 | 1 | 156862 |
| 1 | false | 1 | 1 | 156862 |
| 1 | true | 0 | 0 | skipped |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 78514 |
| 2 | false | 1 | 1 | 78530 |
| 2 | true | 0 | 1 | 78513 |
| 2 | true | 1 | 1 | 78514 |
| 4 | false | 0 | 1 | 44841 |
| 4 | false | 1 | 1 | 44901 |
| 4 | true | 0 | 1 | 44839 |
| 4 | true | 1 | 1 | 44899 |
| 8 | false | 0 | 1 | 28709 |
| 8 | false | 1 | 1 | 31850 |
| 8 | true | 0 | 1 | 28705 |
| 8 | true | 1 | 1 | 28737 |
| 16 | false | 0 | 1 | 17835 |
| 16 | false | 1 | 1 | 21041 |
| 16 | true | 0 | 1 | 17835 |
| 16 | true | 1 | 1 | 21037 |
| 32 | false | 0 | 1 | 17803 |
| 32 | false | 1 | 1 | 19310 |
| 32 | true | 0 | 1 | 17807 |
| 32 | true | 1 | 1 | 22393 |

### small_resnet_int8

| Parallelism | Dual port | Pipeline | Run vectors (tests) | Execution cycles |
| ---: | --- | ---: | ---: | ---: |
| 1 | false | 0 | 1 | 9430041 |
| 1 | false | 1 | 1 | 9430041 |
| 1 | true | 0 | 0 | skipped |
| 1 | true | 1 | 0 | skipped |
| 2 | false | 0 | 1 | 4720116 |
| 2 | false | 1 | 1 | 4724303 |
| 2 | true | 0 | 1 | 4720076 |
| 2 | true | 1 | 1 | 4720093 |
| 4 | false | 0 | 1 | 2364336 |
| 4 | false | 1 | 1 | 2365171 |
| 4 | true | 0 | 1 | 2364288 |
| 4 | true | 1 | 1 | 2365139 |
| 8 | false | 0 | 1 | 1186666 |
| 8 | false | 1 | 1 | 1196560 |
| 8 | true | 0 | 1 | 1186639 |
| 8 | true | 1 | 1 | 1187161 |
| 16 | false | 0 | 1 | 603539 |
| 16 | false | 1 | 1 | 626156 |
| 16 | true | 0 | 1 | 599001 |
| 16 | true | 1 | 1 | 607396 |
| 32 | false | 0 | 1 | 423338 |
| 32 | false | 1 | 1 | 436083 |
| 32 | true | 0 | 1 | 427867 |
| 32 | true | 1 | 1 | 448657 |
